package at.tgm.floodmonitor.grpc;

import at.tgm.floodmonitor.grpc.error.GrpcExceptionInterceptor;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.services.ProtoReflectionServiceV1;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Manages the Netty-shaded gRPC server lifecycle alongside the Spring Boot application.
 */
@Component
public class GrpcServerLifecycle implements SmartLifecycle {

    private static final Logger LOG = LoggerFactory.getLogger(GrpcServerLifecycle.class);

    private final FloodMonitorGrpcService grpcService;
    private final GrpcExceptionInterceptor exceptionInterceptor;
    private final boolean enabled;
    private final String address;
    private final int port;

    private volatile boolean running;
    private Server server;

    public GrpcServerLifecycle(
            FloodMonitorGrpcService grpcService,
            GrpcExceptionInterceptor exceptionInterceptor,
            @Value("${grpc.server.enabled:true}") boolean enabled,
            @Value("${grpc.server.address:0.0.0.0}") String address,
            @Value("${grpc.server.port:9090}") int port) {
        this.grpcService = grpcService;
        this.exceptionInterceptor = exceptionInterceptor;
        this.enabled = enabled;
        this.address = address;
        this.port = port;
    }

    @Override
    public void start() {
        if (!enabled || running) {
            return;
        }
        try {
            server = NettyServerBuilder.forAddress(new InetSocketAddress(address, port))
                    .addService(ServerInterceptors.intercept(grpcService, exceptionInterceptor))
                    .addService(ProtoReflectionServiceV1.newInstance())
                    .build()
                    .start();
            running = true;
            LOG.info("gRPC FloodMonitorService listening on {}:{}", address, server.getPort());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start gRPC server on " + address + ":" + port, ex);
        }
    }

    @Override
    public void stop() {
        if (!running || server == null) {
            return;
        }
        LOG.info("Shutting down gRPC server on port {}", server.getPort());
        server.shutdown();
        try {
            if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
                server.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            server.shutdownNow();
        }
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return server == null ? -1 : server.getPort();
    }
}
