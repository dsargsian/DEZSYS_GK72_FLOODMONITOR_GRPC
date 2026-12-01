package at.tgm.floodmonitor.grpc.error;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import org.springframework.stereotype.Component;

/**
 * gRPC ServerInterceptor that catches uncaught exceptions from service handlers
 * and translates them consistently via {@link GrpcErrorMapper}.
 */
@Component
public class GrpcExceptionInterceptor implements ServerInterceptor {

    private final GrpcErrorMapper errorMapper;

    public GrpcExceptionInterceptor(GrpcErrorMapper errorMapper) {
        this.errorMapper = errorMapper;
    }

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call,
            Metadata headers,
            ServerCallHandler<ReqT, RespT> next) {
        ServerCall.Listener<ReqT> delegate = next.startCall(call, headers);
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(delegate) {
            @Override
            public void onMessage(ReqT message) {
                try {
                    super.onMessage(message);
                } catch (Throwable ex) {
                    closeWithError(call, ex);
                }
            }

            @Override
            public void onHalfClose() {
                try {
                    super.onHalfClose();
                } catch (Throwable ex) {
                    closeWithError(call, ex);
                }
            }

            @Override
            public void onReady() {
                try {
                    super.onReady();
                } catch (Throwable ex) {
                    closeWithError(call, ex);
                }
            }
        };
    }

    private <ReqT, RespT> void closeWithError(ServerCall<ReqT, RespT> call, Throwable ex) {
        Status status = errorMapper.toStatus(ex);
        try {
            call.close(status, new Metadata());
        } catch (IllegalStateException ignored) {
            // Call was already closed by the handler or cancelled by the client.
        }
    }
}
