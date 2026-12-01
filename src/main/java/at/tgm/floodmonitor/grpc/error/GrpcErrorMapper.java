package at.tgm.floodmonitor.grpc.error;

import at.tgm.floodmonitor.exception.ApiException;
import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.StatusRuntimeException;
import java.util.NoSuchElementException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Centralized mapping from domain/application exceptions to sanitized gRPC Status codes.
 * Never leaks stack traces or internal exception details to clients.
 */
@Component
public class GrpcErrorMapper {

    private static final Logger LOG = LoggerFactory.getLogger(GrpcErrorMapper.class);

    public Status toStatus(Throwable throwable) {
        if (throwable instanceof StatusRuntimeException sre) {
            return sanitize(sre.getStatus());
        }
        if (throwable instanceof StatusException se) {
            return sanitize(se.getStatus());
        }
        if (throwable instanceof ApiException apiEx) {
            return mapHttpStatus(apiEx.status, apiEx.getMessage());
        }
        if (throwable instanceof IllegalArgumentException iae) {
            return Status.INVALID_ARGUMENT.withDescription(safeMessage(iae.getMessage(), "Invalid request argument"));
        }
        if (throwable instanceof NoSuchElementException nse) {
            return Status.NOT_FOUND.withDescription(safeMessage(nse.getMessage(), "Requested resource was not found"));
        }
        if (throwable instanceof CancellationException) {
            return Status.CANCELLED.withDescription("Request was cancelled");
        }
        if (throwable instanceof TimeoutException) {
            return Status.DEADLINE_EXCEEDED.withDescription("Request deadline exceeded");
        }
        LOG.error("Unexpected server error during gRPC call", throwable);
        return Status.INTERNAL.withDescription("Internal server error");
    }

    private Status mapHttpStatus(HttpStatus httpStatus, String message) {
        return switch (httpStatus) {
            case BAD_REQUEST -> Status.INVALID_ARGUMENT.withDescription(safeMessage(message, "Invalid request"));
            case NOT_FOUND -> Status.NOT_FOUND.withDescription(safeMessage(message, "Resource not found"));
            case UNAUTHORIZED -> Status.UNAUTHENTICATED.withDescription(safeMessage(message, "Authentication required"));
            case FORBIDDEN -> Status.PERMISSION_DENIED.withDescription(safeMessage(message, "Permission denied"));
            case CONFLICT -> Status.FAILED_PRECONDITION.withDescription(safeMessage(message, "Operation rejected due to current state"));
            case SERVICE_UNAVAILABLE -> Status.UNAVAILABLE.withDescription(safeMessage(message, "Service temporarily unavailable"));
            default -> {
                LOG.error("Unmapped ApiException HTTP status {}: {}", httpStatus, message);
                yield Status.INTERNAL.withDescription("Internal server error");
            }
        };
    }

    private Status sanitize(Status status) {
        // Strip cause so gRPC never serializes or exposes internal exception details.
        return Status.fromCode(status.getCode())
                .withDescription(status.getDescription());
    }

    private String safeMessage(String message, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        return message;
    }
}
