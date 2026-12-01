package at.tgm.floodmonitor.grpc.mapper;

import at.tgm.floodmonitor.grpc.v1.Location;
import at.tgm.floodmonitor.grpc.v1.Measurement;
import at.tgm.floodmonitor.grpc.v1.Station;
import at.tgm.floodmonitor.grpc.v1.StationStatus;
import at.tgm.floodmonitor.grpc.v1.WarningLevel;
import com.google.protobuf.Timestamp;
import java.time.Instant;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Bidirectional mapper between domain model records/enums and generated Protocol Buffer messages.
 */
@Component
public class FloodMonitorMapper {

    public Station toProto(at.tgm.floodmonitor.model.Station domain) {
        Objects.requireNonNull(domain, "station must not be null");
        return Station.newBuilder()
                .setId(domain.id())
                .setName(domain.name())
                .setRiver(domain.river())
                .setLocation(toProto(domain.location()))
                .setNormalWaterLevel(domain.normalWaterLevel())
                .setWarningWaterLevel(domain.warningWaterLevel())
                .setCriticalWaterLevel(domain.criticalWaterLevel())
                .setIsActive(domain.isActive())
                .build();
    }

    public Location toProto(at.tgm.floodmonitor.model.Location domain) {
        Objects.requireNonNull(domain, "location must not be null");
        return Location.newBuilder()
                .setLatitude(domain.latitude())
                .setLongitude(domain.longitude())
                .build();
    }

    public Measurement toProto(at.tgm.floodmonitor.model.Measurement domain) {
        Objects.requireNonNull(domain, "measurement must not be null");
        return Measurement.newBuilder()
                .setStationId(domain.stationId())
                .setTimestamp(toProto(domain.timestamp()))
                .setWaterLevel(domain.waterLevel())
                .setFlowRate(domain.flowRate())
                .setRainfall(domain.rainfall())
                .setTemperature(domain.temperature())
                .setBatteryLevel(domain.batteryLevel())
                .setStatus(toProto(domain.status()))
                .setWarningLevel(toProto(domain.warningLevel()))
                .build();
    }

    public Timestamp toProto(Instant instant) {
        Objects.requireNonNull(instant, "timestamp must not be null");
        return Timestamp.newBuilder()
                .setSeconds(instant.getEpochSecond())
                .setNanos(instant.getNano())
                .build();
    }

    public Instant fromProto(Timestamp timestamp) {
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        if (timestamp.getNanos() < 0 || timestamp.getNanos() >= 1_000_000_000) {
            throw new IllegalArgumentException("Invalid timestamp nanos: " + timestamp.getNanos());
        }
        return Instant.ofEpochSecond(timestamp.getSeconds(), timestamp.getNanos());
    }

    public WarningLevel toProto(at.tgm.floodmonitor.model.WarningLevel level) {
        if (level == null) {
            return WarningLevel.WARNING_LEVEL_UNSPECIFIED;
        }
        return switch (level) {
            case NORMAL -> WarningLevel.WARNING_LEVEL_NORMAL;
            case WARNING -> WarningLevel.WARNING_LEVEL_WARNING;
            case CRITICAL -> WarningLevel.WARNING_LEVEL_CRITICAL;
            case UNKNOWN -> WarningLevel.WARNING_LEVEL_UNKNOWN;
        };
    }

    public at.tgm.floodmonitor.model.WarningLevel fromProto(WarningLevel level) {
        if (level == null) {
            throw new IllegalArgumentException("warning_level must not be null");
        }
        return switch (level) {
            case WARNING_LEVEL_NORMAL -> at.tgm.floodmonitor.model.WarningLevel.NORMAL;
            case WARNING_LEVEL_WARNING -> at.tgm.floodmonitor.model.WarningLevel.WARNING;
            case WARNING_LEVEL_CRITICAL -> at.tgm.floodmonitor.model.WarningLevel.CRITICAL;
            case WARNING_LEVEL_UNKNOWN -> at.tgm.floodmonitor.model.WarningLevel.UNKNOWN;
            case WARNING_LEVEL_UNSPECIFIED ->
                    throw new IllegalArgumentException("warning_level must be a concrete value (not UNSPECIFIED)");
            case UNRECOGNIZED ->
                    throw new IllegalArgumentException("Unrecognized warning_level enum value");
        };
    }

    public StationStatus toProto(at.tgm.floodmonitor.model.StationStatus status) {
        if (status == null) {
            return StationStatus.STATION_STATUS_UNSPECIFIED;
        }
        return switch (status) {
            case ONLINE -> StationStatus.STATION_STATUS_ONLINE;
            case MAINTENANCE -> StationStatus.STATION_STATUS_MAINTENANCE;
            case OFFLINE -> StationStatus.STATION_STATUS_OFFLINE;
        };
    }

    public at.tgm.floodmonitor.model.StationStatus fromProto(StationStatus status) {
        if (status == null) {
            throw new IllegalArgumentException("status must not be null");
        }
        return switch (status) {
            case STATION_STATUS_ONLINE -> at.tgm.floodmonitor.model.StationStatus.ONLINE;
            case STATION_STATUS_MAINTENANCE -> at.tgm.floodmonitor.model.StationStatus.MAINTENANCE;
            case STATION_STATUS_OFFLINE -> at.tgm.floodmonitor.model.StationStatus.OFFLINE;
            case STATION_STATUS_UNSPECIFIED ->
                    throw new IllegalArgumentException("status must be a concrete value (not UNSPECIFIED)");
            case UNRECOGNIZED ->
                    throw new IllegalArgumentException("Unrecognized station status enum value");
        };
    }
}
