package at.tgm.floodmonitor.grpc;

import at.tgm.floodmonitor.grpc.mapper.FloodMonitorMapper;
import at.tgm.floodmonitor.model.Measurement;
import at.tgm.floodmonitor.model.WarningLevel;
import at.tgm.floodmonitor.repository.MonitorRepository;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Manages active server-streaming measurement subscriptions.
 *
 * <p>Slow-client strategy: each subscription owns a bounded {@link ArrayBlockingQueue} of
 * configurable capacity (default 64). Measurements are enqueued without blocking the simulator
 * thread and drained serially by a dedicated worker task so {@code StreamObserver} access is
 * strictly serialized. If a client cannot keep up and its queue overflows, the subscription is
 * removed and terminated with {@link Status#RESOURCE_EXHAUSTED}.</p>
 */
@Component
public class MeasurementSubscriptionManager {

    private static final Logger LOG = LoggerFactory.getLogger(MeasurementSubscriptionManager.class);

    private final MonitorRepository repository;
    private final FloodMonitorMapper mapper;
    private final int queueCapacity;
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();
    private final ExecutorService deliveryExecutor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "grpc-stream-delivery");
        thread.setDaemon(true);
        return thread;
    });
    private final Consumer<Measurement> repositoryListener = this::onMeasurementStored;

    public MeasurementSubscriptionManager(
            MonitorRepository repository,
            FloodMonitorMapper mapper,
            @Value("${grpc.stream.queue-capacity:64}") int queueCapacity) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("grpc.stream.queue-capacity must be positive");
        }
        this.repository = repository;
        this.mapper = mapper;
        this.queueCapacity = queueCapacity;
        this.repository.addMeasurementListener(repositoryListener);
    }

    public void subscribe(
            String stationId,
            WarningLevel warningLevelFilter,
            ServerCallStreamObserver<at.tgm.floodmonitor.grpc.v1.Measurement> observer) {
        Subscription subscription = new Subscription(stationId, warningLevelFilter, observer, queueCapacity);
        subscriptions.add(subscription);

        observer.setOnCancelHandler(() -> {
            LOG.debug("Client cancelled subscription for station {}", stationId);
            cancel(subscription);
        });

        Context.current().addListener(context -> {
            LOG.debug("gRPC context cancelled/expired for station {}", stationId);
            cancel(subscription);
        }, deliveryExecutor);

        LOG.debug("Registered subscription for station {} (filter={}, active={})",
                stationId, warningLevelFilter, subscriptions.size());
    }

    public int activeSubscriptionCount() {
        return subscriptions.size();
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    private void onMeasurementStored(Measurement measurement) {
        if (subscriptions.isEmpty()) {
            return;
        }
        at.tgm.floodmonitor.grpc.v1.Measurement proto = null;
        for (Subscription subscription : subscriptions) {
            if (!subscription.matches(measurement)) {
                continue;
            }
            if (proto == null) {
                proto = mapper.toProto(measurement);
            }
            subscription.enqueue(proto);
        }
    }

    private void cancel(Subscription subscription) {
        if (subscriptions.remove(subscription)) {
            subscription.markCancelled();
            LOG.debug("Removed subscription for station {} (active={})",
                    subscription.stationId, subscriptions.size());
        }
    }

    @PreDestroy
    public void shutdown() {
        repository.removeMeasurementListener(repositoryListener);
        for (Subscription subscription : subscriptions) {
            if (subscriptions.remove(subscription)) {
                subscription.terminateWithError(
                        Status.UNAVAILABLE.withDescription("Server is shutting down"));
            }
        }
        deliveryExecutor.shutdownNow();
    }

    private final class Subscription {
        private final String stationId;
        private final WarningLevel warningLevelFilter;
        private final ServerCallStreamObserver<at.tgm.floodmonitor.grpc.v1.Measurement> observer;
        private final ArrayBlockingQueue<at.tgm.floodmonitor.grpc.v1.Measurement> queue;
        private final AtomicBoolean terminated = new AtomicBoolean(false);
        private final AtomicBoolean draining = new AtomicBoolean(false);
        private final Object observerLock = new Object();

        private Subscription(
                String stationId,
                WarningLevel warningLevelFilter,
                ServerCallStreamObserver<at.tgm.floodmonitor.grpc.v1.Measurement> observer,
                int capacity) {
            this.stationId = stationId;
            this.warningLevelFilter = warningLevelFilter;
            this.observer = observer;
            this.queue = new ArrayBlockingQueue<>(capacity);
        }

        boolean matches(Measurement measurement) {
            if (!stationId.equals(measurement.stationId())) {
                return false;
            }
            return warningLevelFilter == null || warningLevelFilter == measurement.warningLevel();
        }

        void enqueue(at.tgm.floodmonitor.grpc.v1.Measurement measurement) {
            if (terminated.get() || observer.isCancelled()) {
                cancel(this);
                return;
            }
            if (!queue.offer(measurement)) {
                LOG.warn("Slow client for station {} exceeded buffer capacity ({}); terminating stream",
                        stationId, queueCapacity);
                subscriptions.remove(this);
                terminateWithError(Status.RESOURCE_EXHAUSTED.withDescription(
                        "Client is too slow; stream buffer capacity (" + queueCapacity + ") exceeded"));
                return;
            }
            scheduleDrain();
        }

        void markCancelled() {
            if (terminated.compareAndSet(false, true)) {
                queue.clear();
            }
        }

        void terminateWithError(Status status) {
            if (terminated.compareAndSet(false, true)) {
                queue.clear();
                synchronized (observerLock) {
                    if (!observer.isCancelled()) {
                        try {
                            observer.onError(status.asRuntimeException());
                        } catch (IllegalStateException ignored) {
                            // Stream was already closed/cancelled concurrently.
                        }
                    }
                }
            }
        }

        private void scheduleDrain() {
            if (draining.compareAndSet(false, true)) {
                deliveryExecutor.execute(this::drainLoop);
            }
        }

        private void drainLoop() {
            try {
                while (!terminated.get()) {
                    if (observer.isCancelled()) {
                        cancel(this);
                        return;
                    }
                    at.tgm.floodmonitor.grpc.v1.Measurement next = queue.poll();
                    if (next == null) {
                        return;
                    }
                    synchronized (observerLock) {
                        if (terminated.get() || observer.isCancelled()) {
                            cancel(this);
                            return;
                        }
                        try {
                            observer.onNext(next);
                        } catch (IllegalStateException ex) {
                            cancel(this);
                            return;
                        }
                    }
                }
            } finally {
                draining.set(false);
                if (!terminated.get() && !queue.isEmpty()) {
                    scheduleDrain();
                }
            }
        }
    }
}
