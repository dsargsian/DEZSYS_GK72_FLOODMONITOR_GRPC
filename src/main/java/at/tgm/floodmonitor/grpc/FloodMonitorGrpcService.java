package at.tgm.floodmonitor.grpc;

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
import at.tgm.floodmonitor.model.WarningLevel;
import at.tgm.floodmonitor.service.MonitorService;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.stereotype.Service;

/**
 * gRPC service implementation delegating all business operations to {@link MonitorService}
 * and live streaming to {@link MeasurementSubscriptionManager}.
 */
@Service
public class FloodMonitorGrpcService extends FloodMonitorServiceGrpc.FloodMonitorServiceImplBase {

    private final MonitorService monitorService;
    private final FloodMonitorMapper mapper;
    private final MeasurementSubscriptionManager subscriptionManager;

    public FloodMonitorGrpcService(
            MonitorService monitorService,
            FloodMonitorMapper mapper,
            MeasurementSubscriptionManager subscriptionManager) {
        this.monitorService = monitorService;
        this.mapper = mapper;
        this.subscriptionManager = subscriptionManager;
    }

    @Override
    public void listStations(ListStationsRequest request, StreamObserver<ListStationsResponse> responseObserver) {
        String river = request.hasRiver() ? requireNonBlank(request.getRiver(), "river") : null;
        Boolean isActive = request.hasIsActive() ? request.getIsActive() : null;
        WarningLevel warningLevel = request.hasWarningLevel() ? mapper.fromProto(request.getWarningLevel()) : null;

        List<Station> stations = monitorService.stations(river, isActive, warningLevel).stream()
                .map(mapper::toProto)
                .toList();

        responseObserver.onNext(ListStationsResponse.newBuilder()
                .addAllStations(stations)
                .setTotalCount(stations.size())
                .build());
        responseObserver.onCompleted();
    }

    @Override
    public void getStation(GetStationRequest request, StreamObserver<Station> responseObserver) {
        String stationId = requireNonBlank(request.getStationId(), "station_id");
        Station station = mapper.toProto(monitorService.station(stationId));
        responseObserver.onNext(station);
        responseObserver.onCompleted();
    }

    @Override
    public void getLatestMeasurement(GetLatestMeasurementRequest request, StreamObserver<Measurement> responseObserver) {
        String stationId = requireNonBlank(request.getStationId(), "station_id");
        at.tgm.floodmonitor.model.Measurement latest = monitorService.latest(stationId);
        if (latest == null) {
            throw new NoSuchElementException("No measurement available for station " + stationId);
        }
        responseObserver.onNext(mapper.toProto(latest));
        responseObserver.onCompleted();
    }

    @Override
    public void listMeasurements(ListMeasurementsRequest request, StreamObserver<ListMeasurementsResponse> responseObserver) {
        String stationId = requireNonBlank(request.getStationId(), "station_id");
        Instant from = request.hasFrom() ? mapper.fromProto(request.getFrom()) : null;
        Instant to = request.hasTo() ? mapper.fromProto(request.getTo()) : null;
        Integer limit = request.hasLimit() ? request.getLimit() : null;
        WarningLevel warningLevel = request.hasWarningLevel() ? mapper.fromProto(request.getWarningLevel()) : null;

        List<Measurement> measurements = monitorService.history(stationId, from, to, limit, warningLevel).stream()
                .map(mapper::toProto)
                .toList();

        responseObserver.onNext(ListMeasurementsResponse.newBuilder()
                .addAllMeasurements(measurements)
                .build());
        responseObserver.onCompleted();
    }

    @Override
    public void listAlerts(ListAlertsRequest request, StreamObserver<ListAlertsResponse> responseObserver) {
        String river = request.hasRiver() ? requireNonBlank(request.getRiver(), "river") : null;
        WarningLevel warningLevel = null;
        if (request.hasWarningLevel()) {
            warningLevel = mapper.fromProto(request.getWarningLevel());
            if (warningLevel != WarningLevel.WARNING && warningLevel != WarningLevel.CRITICAL) {
                throw new IllegalArgumentException("Alert warning_level filter must be WARNING or CRITICAL");
            }
        }

        List<Measurement> alerts = monitorService.alerts(river, warningLevel).stream()
                .map(mapper::toProto)
                .toList();

        responseObserver.onNext(ListAlertsResponse.newBuilder()
                .addAllAlerts(alerts)
                .build());
        responseObserver.onCompleted();
    }

    @Override
    public void subscribeMeasurements(
            SubscribeMeasurementsRequest request,
            StreamObserver<Measurement> responseObserver) {
        String stationId = requireNonBlank(request.getStationId(), "station_id");
        // Verify the station exists before registering the subscription.
        monitorService.station(stationId);
        WarningLevel warningLevelFilter = request.hasWarningLevel()
                ? mapper.fromProto(request.getWarningLevel())
                : null;

        ServerCallStreamObserver<Measurement> serverObserver =
                (ServerCallStreamObserver<Measurement>) responseObserver;
        subscriptionManager.subscribe(stationId, warningLevelFilter, serverObserver);
    }

    private String requireNonBlank(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        return value.trim();
    }
}
