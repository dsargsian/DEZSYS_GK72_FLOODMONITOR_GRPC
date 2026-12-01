package at.tgm.floodmonitor.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import at.tgm.floodmonitor.grpc.mapper.FloodMonitorMapper;
import at.tgm.floodmonitor.grpc.v1.StationStatus;
import at.tgm.floodmonitor.grpc.v1.WarningLevel;
import at.tgm.floodmonitor.model.Location;
import at.tgm.floodmonitor.model.Measurement;
import at.tgm.floodmonitor.model.Station;
import com.google.protobuf.Timestamp;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FloodMonitorMapperTest {

    private final FloodMonitorMapper mapper = new FloodMonitorMapper();

    @Test
    void preservesTimestampSecondsAndNanosDuringRoundTrip() {
        Instant original = Instant.parse("2026-12-01T14:30:45.987654321Z");

        Timestamp proto = mapper.toProto(original);
        Instant roundTripped = mapper.fromProto(proto);

        assertThat(proto.getSeconds()).isEqualTo(original.getEpochSecond());
        assertThat(proto.getNanos()).isEqualTo(original.getNano());
        assertThat(roundTripped).isEqualTo(original);
    }

    @Test
    void preservesAllWarningLevelAndStationStatusEnums() {
        for (at.tgm.floodmonitor.model.WarningLevel level : at.tgm.floodmonitor.model.WarningLevel.values()) {
            WarningLevel proto = mapper.toProto(level);
            assertThat(proto).isNotEqualTo(WarningLevel.WARNING_LEVEL_UNSPECIFIED);
            assertThat(mapper.fromProto(proto)).isEqualTo(level);
        }

        for (at.tgm.floodmonitor.model.StationStatus status : at.tgm.floodmonitor.model.StationStatus.values()) {
            StationStatus proto = mapper.toProto(status);
            assertThat(proto).isNotEqualTo(StationStatus.STATION_STATUS_UNSPECIFIED);
            assertThat(mapper.fromProto(proto)).isEqualTo(status);
        }

        assertThatThrownBy(() -> mapper.fromProto(WarningLevel.WARNING_LEVEL_UNSPECIFIED))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mapper.fromProto(StationStatus.STATION_STATUS_UNSPECIFIED))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void mapsStationAndMeasurementFieldsAccurately() {
        Instant ts = Instant.parse("2026-12-01T12:00:00.123456789Z");
        Station station = new Station("ST-001", "Wien Nussdorf", "Donau",
                new Location(48.259, 16.367), 250.0, 320.0, 400.0, true);
        Measurement measurement = new Measurement("ST-001", ts, 355.5, 853.2, 12.4, 15.8, 91.25,
                at.tgm.floodmonitor.model.StationStatus.ONLINE,
                at.tgm.floodmonitor.model.WarningLevel.WARNING);

        at.tgm.floodmonitor.grpc.v1.Station protoStation = mapper.toProto(station);
        assertThat(protoStation.getId()).isEqualTo("ST-001");
        assertThat(protoStation.getName()).isEqualTo("Wien Nussdorf");
        assertThat(protoStation.getRiver()).isEqualTo("Donau");
        assertThat(protoStation.getLocation().getLatitude()).isEqualTo(48.259);
        assertThat(protoStation.getLocation().getLongitude()).isEqualTo(16.367);
        assertThat(protoStation.getNormalWaterLevel()).isEqualTo(250.0);
        assertThat(protoStation.getWarningWaterLevel()).isEqualTo(320.0);
        assertThat(protoStation.getCriticalWaterLevel()).isEqualTo(400.0);
        assertThat(protoStation.getIsActive()).isTrue();

        at.tgm.floodmonitor.grpc.v1.Measurement protoMeasurement = mapper.toProto(measurement);
        assertThat(protoMeasurement.getStationId()).isEqualTo("ST-001");
        assertThat(mapper.fromProto(protoMeasurement.getTimestamp())).isEqualTo(ts);
        assertThat(protoMeasurement.getWaterLevel()).isEqualTo(355.5);
        assertThat(protoMeasurement.getFlowRate()).isEqualTo(853.2);
        assertThat(protoMeasurement.getRainfall()).isEqualTo(12.4);
        assertThat(protoMeasurement.getTemperature()).isEqualTo(15.8);
        assertThat(protoMeasurement.getBatteryLevel()).isEqualTo(91.25);
        assertThat(protoMeasurement.getStatus()).isEqualTo(StationStatus.STATION_STATUS_ONLINE);
        assertThat(protoMeasurement.getWarningLevel()).isEqualTo(WarningLevel.WARNING_LEVEL_WARNING);
    }
}
