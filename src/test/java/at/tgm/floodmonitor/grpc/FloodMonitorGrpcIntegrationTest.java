package at.tgm.floodmonitor.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import at.tgm.floodmonitor.grpc.error.GrpcErrorMapper;
import at.tgm.floodmonitor.grpc.error.GrpcExceptionInterceptor;
import at.tgm.floodmonitor.grpc.mapper.FloodMonitorMapper;
import at.tgm.floodmonitor.grpc.v1.FloodMonitorServiceGrpc;
import at.tgm.floodmonitor.grpc.v1.GetLatestMeasurementRequest;
import at.tgm.floodmonitor.grpc.v1.GetStationRequest;
import at.tgm.floodmonitor.grpc.v1.ListAlertsRequest;
import at.tgm.floodmonitor.grpc.v1.ListAlertsResponse;
import at.tgm.floodmonitor.grpc.v1.ListMeasurementsRequest;
import at.tgm.floodmonitor.grpc.v1.ListMeasurementsResponse;
import at.tgm.floodmonitor.grpc.v1.ListStationsRequest;
import at.tgm.floodmonitor.grpc.v1.ListStationsResponse;
import at.tgm.floodmonitor.grpc.v1.Measurement;
import at.tgm.floodmonitor.grpc.v1.Station;
import at.tgm.floodmonitor.grpc.v1.SubscribeMeasurementsRequest;
import at.tgm.floodmonitor.grpc.v1.WarningLevel;
import at.tgm.floodmonitor.model.Location;
import at.tgm.floodmonitor.model.StationStatus;
import at.tgm.floodmonitor.repository.MonitorRepository;
import at.tgm.floodmonitor.service.MonitorService;
import at.tgm.floodmonitor.service.WarningService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import io.grpc.stub.StreamObserver;
import jakarta.validation.Validation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FloodMonitorGrpcIntegrationTest {

    private static final Instant BASE_TIME = Instant.parse("2026-12-01T12:00:00Z");

    private MutableClock clock;
    private MonitorRepository repository;
    private WarningService warningService;
    private MonitorService monitorService;
    private FloodMonitorMapper mapper;
    private MeasurementSubscriptionManager subscriptionManager;
    private FloodMonitorGrpcService grpcService;

    private Server server;
    private ManagedChannel channel;
    private FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub blockingStub;
    private FloodMonitorServiceGrpc.FloodMonitorServiceStub asyncStub;

    @BeforeEach
    void setUp() throws Exception {
        clock = new MutableClock(BASE_TIME);
        repository = new MonitorRepository(10_000);
        warningService = new WarningService(clock, Duration.ofMinutes(2));
        monitorService = new MonitorService(
                repository,
                warningService,
                Validation.buildDefaultValidatorFactory().getValidator(),
                new ObjectMapper(),
                "local");
        mapper = new FloodMonitorMapper();
        subscriptionManager = new MeasurementSubscriptionManager(repository, mapper, 4);
        grpcService = new FloodMonitorGrpcService(monitorService, mapper, subscriptionManager);

        seedStations();

        String serverName = InProcessServerBuilder.generateName();
        GrpcExceptionInterceptor interceptor = new GrpcExceptionInterceptor(new GrpcErrorMapper());
        server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(ServerInterceptors.intercept(grpcService, interceptor))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(serverName)
                .directExecutor()
                .build();
        blockingStub = FloodMonitorServiceGrpc.newBlockingStub(channel);
        asyncStub = FloodMonitorServiceGrpc.newStub(channel);
    }

    @AfterEach
    void tearDown() throws Exception {
        subscriptionManager.shutdown();
        if (channel != null) {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
        if (server != null) {
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private void seedStations() {
        repository.save(new at.tgm.floodmonitor.model.Station(
                "ST-001", "Wien Nussdorf", "Donau", new Location(48.259, 16.367), 250, 320, 400, true));
        repository.save(new at.tgm.floodmonitor.model.Station(
                "ST-002", "Krems Stein", "Donau", new Location(48.401, 15.587), 280, 350, 430, true));
        repository.save(new at.tgm.floodmonitor.model.Station(
                "ST-003", "Steyr Zentrum", "Enns", new Location(48.040, 14.421), 160, 230, 300, false));
    }

    private at.tgm.floodmonitor.model.Measurement sampleMeasurement(
            String stationId, Instant timestamp, double waterLevel, StationStatus status) {
        at.tgm.floodmonitor.model.Station station = repository.station(stationId).orElseThrow();
        at.tgm.floodmonitor.model.WarningLevel level = status == StationStatus.OFFLINE
                ? at.tgm.floodmonitor.model.WarningLevel.UNKNOWN
                : warningService.calculate(station, waterLevel);
        return new at.tgm.floodmonitor.model.Measurement(
                stationId, timestamp, waterLevel, waterLevel * 2.4, 5.0, 14.0, 90.0, status, level);
    }

    @Test
    void retrieveAllStations() {
        ListStationsResponse response = blockingStub.listStations(ListStationsRequest.getDefaultInstance());
        assertThat(response.getStationsList())
                .extracting(Station::getId)
                .containsExactly("ST-001", "ST-002", "ST-003");
        assertThat(response.hasTotalCount()).isTrue();
        assertThat(response.getTotalCount()).isEqualTo(3);
    }

    @Test
    void retrieveExistingStation() {
        Station station = blockingStub.getStation(GetStationRequest.newBuilder().setStationId("ST-001").build());
        assertThat(station.getId()).isEqualTo("ST-001");
        assertThat(station.getName()).isEqualTo("Wien Nussdorf");
        assertThat(station.getRiver()).isEqualTo("Donau");
        assertThat(station.getIsActive()).isTrue();
    }

    @Test
    void requestUnknownStationReturnsNotFound() {
        assertThatThrownBy(() -> blockingStub.getStation(
                GetStationRequest.newBuilder().setStationId("ST-999").build()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(ex -> ((StatusRuntimeException) ex).getStatus().getCode())
                .isEqualTo(Status.Code.NOT_FOUND);
    }

    @Test
    void retrieveLatestMeasurement() {
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(30), 260, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(10), 330, StationStatus.ONLINE));

        Measurement latest = blockingStub.getLatestMeasurement(
                GetLatestMeasurementRequest.newBuilder().setStationId("ST-001").build());

        assertThat(latest.getStationId()).isEqualTo("ST-001");
        assertThat(latest.getWaterLevel()).isEqualTo(330.0);
        assertThat(latest.getWarningLevel()).isEqualTo(WarningLevel.WARNING_LEVEL_WARNING);
        assertThat(mapper.fromProto(latest.getTimestamp())).isEqualTo(BASE_TIME.minusSeconds(10));
    }

    @Test
    void filterMeasurementsByTimePeriod() {
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(60), 250, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(30), 270, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(10), 290, StationStatus.ONLINE));

        ListMeasurementsResponse response = blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setFrom(mapper.toProto(BASE_TIME.minusSeconds(40)))
                .setTo(mapper.toProto(BASE_TIME.minusSeconds(20)))
                .build());

        assertThat(response.getMeasurementsList()).hasSize(1);
        assertThat(response.getMeasurements(0).getWaterLevel()).isEqualTo(270.0);
    }

    @Test
    void rejectPeriodWhereFromIsAfterTo() {
        assertThatThrownBy(() -> blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setFrom(mapper.toProto(BASE_TIME))
                .setTo(mapper.toProto(BASE_TIME.minusSeconds(60)))
                .build()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(ex -> ((StatusRuntimeException) ex).getStatus().getCode())
                .isEqualTo(Status.Code.INVALID_ARGUMENT);
    }

    @Test
    void distinguishOmittedIsActiveFilterFromFalse() {
        ListStationsResponse all = blockingStub.listStations(ListStationsRequest.getDefaultInstance());
        ListStationsResponse inactiveOnly = blockingStub.listStations(
                ListStationsRequest.newBuilder().setIsActive(false).build());
        ListStationsResponse activeOnly = blockingStub.listStations(
                ListStationsRequest.newBuilder().setIsActive(true).build());

        assertThat(all.getStationsList()).extracting(Station::getId)
                .containsExactly("ST-001", "ST-002", "ST-003");
        assertThat(inactiveOnly.getStationsList()).extracting(Station::getId)
                .containsExactly("ST-003");
        assertThat(activeOnly.getStationsList()).extracting(Station::getId)
                .containsExactly("ST-001", "ST-002");
    }

    @Test
    void calculateWarningLevelsIncludingExactBoundariesAndStaleness() {
        at.tgm.floodmonitor.model.Station st = repository.station("ST-001").orElseThrow();
        // Boundaries: normal=250, warning=320, critical=400
        assertThat(warningService.calculate(st, 319.99)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.NORMAL);
        assertThat(warningService.calculate(st, 320.0)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.WARNING);
        assertThat(warningService.calculate(st, 399.99)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.WARNING);
        assertThat(warningService.calculate(st, 400.0)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.CRITICAL);

        // Fresh vs outdated measurement
        var fresh = sampleMeasurement("ST-001", BASE_TIME.minusSeconds(119), 410.0, StationStatus.ONLINE);
        var outdated = sampleMeasurement("ST-001", BASE_TIME.minusSeconds(121), 410.0, StationStatus.ONLINE);
        assertThat(warningService.current(st, fresh)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.CRITICAL);
        assertThat(warningService.current(st, outdated)).isEqualTo(at.tgm.floodmonitor.model.WarningLevel.UNKNOWN);
    }

    @Test
    void applyDefaultLimitAndRejectLimitsOutsideAllowedRange() {
        for (int i = 0; i < 120; i++) {
            repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(120L - i), 250 + i * 0.1, StationStatus.ONLINE));
        }

        ListMeasurementsResponse defaultLimited = blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-001").build());
        assertThat(defaultLimited.getMeasurementsCount()).isEqualTo(MonitorService.DEFAULT_LIMIT);

        assertThatThrownBy(() -> blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-001").setLimit(0).build()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(ex -> ((StatusRuntimeException) ex).getStatus().getCode())
                .isEqualTo(Status.Code.INVALID_ARGUMENT);

        assertThatThrownBy(() -> blockingStub.listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-001").setLimit(MonitorService.MAX_LIMIT + 1).build()))
                .isInstanceOf(StatusRuntimeException.class)
                .extracting(ex -> ((StatusRuntimeException) ex).getStatus().getCode())
                .isEqualTo(Status.Code.INVALID_ARGUMENT);
    }

    @Test
    void returnEmptyListWhenNoMeasurementsMatch() {
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(10), 260, StationStatus.ONLINE));

        ListMeasurementsResponse response = blockingStub.listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL)
                .build());

        assertThat(response.getMeasurementsList()).isEmpty();
    }

    @Test
    void listAlertsReturnsOnlyFreshWarningOrCriticalAndFiltersCorrectly() {
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(10), 340, StationStatus.ONLINE)); // WARNING
        repository.add(sampleMeasurement("ST-002", BASE_TIME.minusSeconds(10), 450, StationStatus.ONLINE)); // CRITICAL

        ListAlertsResponse allAlerts = blockingStub.listAlerts(ListAlertsRequest.getDefaultInstance());
        assertThat(allAlerts.getAlertsList()).extracting(Measurement::getStationId)
                .containsExactly("ST-001", "ST-002");

        ListAlertsResponse criticalOnly = blockingStub.listAlerts(ListAlertsRequest.newBuilder()
                .setRiver("Donau")
                .setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL)
                .build());
        assertThat(criticalOnly.getAlertsList()).extracting(Measurement::getStationId)
                .containsExactly("ST-002");

        // Advance clock past staleAfter (2m): alerts should become outdated and disappear
        clock.advance(Duration.ofMinutes(3));
        ListAlertsResponse afterStale = blockingStub.listAlerts(ListAlertsRequest.getDefaultInstance());
        assertThat(afterStale.getAlertsList()).isEmpty();
    }

    @Test
    void deliverMultipleNewMeasurementsThroughSubscriptionWithoutReplayingHistory() throws Exception {
        // Pre-existing historical measurement must NOT be replayed
        repository.add(sampleMeasurement("ST-001", BASE_TIME.minusSeconds(30), 255, StationStatus.ONLINE));

        List<Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(2);
        Context.CancellableContext callContext = Context.current().withCancellation();

        callContext.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                }));

        assertThat(subscriptionManager.activeSubscriptionCount()).isEqualTo(1);

        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(1), 265, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(2), 335, StationStatus.ONLINE));

        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received).extracting(Measurement::getWaterLevel).containsExactly(265.0, 335.0);

        callContext.cancel(null);
    }

    @Test
    void excludeMeasurementsFromOtherStationsOrWarningLevels() throws Exception {
        List<Measurement> received = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        Context.CancellableContext callContext = Context.current().withCancellation();

        callContext.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder()
                        .setStationId("ST-001")
                        .setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL)
                        .build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {
                        received.add(value);
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                }));

        // Should be excluded: different station, or same station with NORMAL/WARNING level
        repository.add(sampleMeasurement("ST-002", BASE_TIME.plusSeconds(1), 460, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(2), 260, StationStatus.ONLINE));
        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(3), 340, StationStatus.ONLINE));
        // Should be delivered: ST-001 + CRITICAL
        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(4), 420, StationStatus.ONLINE));

        assertThat(latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(received).hasSize(1);
        assertThat(received.get(0).getStationId()).isEqualTo("ST-001");
        assertThat(received.get(0).getWarningLevel()).isEqualTo(WarningLevel.WARNING_LEVEL_CRITICAL);
        assertThat(received.get(0).getWaterLevel()).isEqualTo(420.0);

        callContext.cancel(null);
    }

    @Test
    void removeSubscriptionAfterClientCancellation() throws Exception {
        Context.CancellableContext callContext = Context.current().withCancellation();
        callContext.run(() -> asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new StreamObserver<>() {
                    @Override
                    public void onNext(Measurement value) {
                    }

                    @Override
                    public void onError(Throwable t) {
                    }

                    @Override
                    public void onCompleted() {
                    }
                }));

        assertThat(subscriptionManager.activeSubscriptionCount()).isEqualTo(1);

        callContext.cancel(null);

        long deadline = System.currentTimeMillis() + 3000;
        while (subscriptionManager.activeSubscriptionCount() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(subscriptionManager.activeSubscriptionCount()).isZero();
    }

    @Test
    void observeDeadlineExceededForDeliberatelyDelayedRequest() throws Exception {
        String delayedServerName = InProcessServerBuilder.generateName();
        ServerInterceptor delayInterceptor = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return next.startCall(call, headers);
            }
        };

        Server delayedServer = InProcessServerBuilder.forName(delayedServerName)
                .addService(ServerInterceptors.intercept(grpcService, delayInterceptor))
                .build()
                .start();
        ManagedChannel delayedChannel = InProcessChannelBuilder.forName(delayedServerName).build();
        try {
            var delayedStub = FloodMonitorServiceGrpc.newBlockingStub(delayedChannel)
                    .withDeadlineAfter(50, TimeUnit.MILLISECONDS);

            assertThatThrownBy(() -> delayedStub.listStations(ListStationsRequest.getDefaultInstance()))
                    .isInstanceOf(StatusRuntimeException.class)
                    .extracting(ex -> ((StatusRuntimeException) ex).getStatus().getCode())
                    .isEqualTo(Status.Code.DEADLINE_EXCEEDED);
        } finally {
            delayedChannel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
            delayedServer.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void slowClientExceedingBoundedQueueReceivesResourceExhausted() throws Exception {
        CountDownLatch slowClientBlocking = new CountDownLatch(1);
        CountDownLatch errorLatch = new CountDownLatch(1);
        AtomicReference<Throwable> terminalError = new AtomicReference<>();

        // Use a non-direct channel/server or block inside onNext on the delivery thread
        asyncStub.subscribeMeasurements(
                SubscribeMeasurementsRequest.newBuilder().setStationId("ST-001").build(),
                new ClientResponseObserver<SubscribeMeasurementsRequest, Measurement>() {
                    @Override
                    public void beforeStart(ClientCallStreamObserver<SubscribeMeasurementsRequest> requestStream) {
                    }

                    @Override
                    public void onNext(Measurement value) {
                        slowClientBlocking.countDown();
                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }

                    @Override
                    public void onError(Throwable t) {
                        terminalError.set(t);
                        errorLatch.countDown();
                    }

                    @Override
                    public void onCompleted() {
                    }
                });

        // First measurement enters onNext and blocks the delivery thread
        repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(1), 260, StationStatus.ONLINE));
        assertThat(slowClientBlocking.await(2, TimeUnit.SECONDS)).isTrue();

        // Burst more than queue capacity (4) while client is blocked -> triggers RESOURCE_EXHAUSTED
        for (int i = 2; i <= 12; i++) {
            repository.add(sampleMeasurement("ST-001", BASE_TIME.plusSeconds(i), 260 + i, StationStatus.ONLINE));
        }

        assertThat(errorLatch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(terminalError.get()).isInstanceOf(StatusRuntimeException.class);
        assertThat(((StatusRuntimeException) terminalError.get()).getStatus().getCode())
                .isEqualTo(Status.Code.RESOURCE_EXHAUSTED);
        assertThat(subscriptionManager.activeSubscriptionCount()).isZero();
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        private MutableClock(Instant initial) {
            this.current = initial;
        }

        void advance(Duration duration) {
            this.current = this.current.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }
}
