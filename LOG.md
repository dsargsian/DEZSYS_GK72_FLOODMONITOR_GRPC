# Implementation Log — DEZSYS_GK72_FLOODMONITOR_GRPC

## 1. Starting Point & Analysis

- Inspected the reference HelloWorld repository (`DEZSYS_GK_HELLOWORLD_GRPC`) to understand the course's gRPC Java + Python setup (`grpc-netty`, `grpc-protobuf`, `grpc-stub`, `protoc-gen-grpc-java`, `grpcio`, `grpcio-tools`).
- Reused the existing `DEZSYS_GK71_FLOODMONITOR_REST` project (`at.tgm.floodmonitor`), preserving its domain model (`Station`, `Location`, `Measurement`, `WarningLevel`, `StationStatus`), `MonitorRepository`, `SimulationService`, `WarningService`, `MonitorJobs`, and parallel REST controller (`StationController`).

## 2. Project Setup & Build-Integrated Code Generation

- Configured `pom.xml` with:
  - `os-maven-plugin` (`1.7.1`) for automatic platform classifier detection (`windows-x86_64`, `linux-x86_64`, `osx-aarch_64`).
  - `protobuf-maven-plugin` (`0.6.1`) compiling `src/main/proto/flood_monitor.proto` with `protoc` (`3.25.8`) and `protoc-gen-grpc-java` (`1.70.0`).
  - `grpc-netty-shaded`, `grpc-protobuf`, `grpc-stub`, `grpc-services` (Server Reflection), and `grpc-testing` + `grpc-inprocess` for tests.
- Verified clean build via `mvn clean verify` without manually invoking `protoc`.

## 3. Service Contract (`src/main/proto/flood_monitor.proto`)

- Defined `syntax = "proto3";`, `package floodmonitor.v1;`, `option java_package = "at.tgm.floodmonitor.grpc.v1";`, `option java_multiple_files = true;`, and `import "google/protobuf/timestamp.proto";`.
- Used prefixed enums with explicit zero values (`WARNING_LEVEL_UNSPECIFIED = 0`, `STATION_STATUS_UNSPECIFIED = 0`) and domain state `WARNING_LEVEL_UNKNOWN = 4`.
- Used proto3 `optional` fields for presence-aware filters (`optional bool is_active`, `optional string river`, `optional int32 limit`, `optional WarningLevel warning_level`).

## 4. Extending Simulation & Repository for Live Streaming

- Extended `MonitorRepository` with a `CopyOnWriteArrayList<Consumer<Measurement>>` listener mechanism.
- **Important concurrency design**: `MonitorRepository.add(Measurement)` stores the measurement inside `synchronized (this)` and dispatches to listeners **outside** the synchronized block, preventing lock-ordering deadlocks between the simulator thread and gRPC delivery threads.
- Opening a gRPC subscription never starts another simulator; all clients observe the single `@Scheduled` simulation in `MonitorJobs`.

## 5. gRPC Service, Error Handling & Slow-Client Management

- **`FloodMonitorMapper`**: Converts domain records/enums to and from generated Protobuf classes, preserving `Instant` epoch seconds and nanoseconds accurately.
- **`GrpcErrorMapper` & `GrpcExceptionInterceptor`**: Centralizes exception-to-status mapping (`ApiException`, `IllegalArgumentException`, `NoSuchElementException`, `TimeoutException`, `CancellationException`, and unexpected exceptions -> sanitized `INTERNAL` without stack traces).
- **`MeasurementSubscriptionManager`**:
  - Validates requests before subscribing; does not replay historical measurements.
  - Each subscription owns a bounded `ArrayBlockingQueue` (default `grpc.stream.queue-capacity=64`).
  - A serialized drain loop guarantees `StreamObserver.onNext()` is never called concurrently or after a terminal callback (`onError`/`onCompleted`).
  - Slow clients whose queue fills up are evicted cleanly and terminated with `Status.RESOURCE_EXHAUSTED`.
  - Client cancellation and deadline expiry are handled via both `ServerCallStreamObserver.setOnCancelHandler` and `Context.current().addListener`, immediately removing the subscription and freeing resources.
- **`GrpcServerLifecycle`**: Implements Spring `SmartLifecycle`, starting `NettyServerBuilder` on configurable `grpc.server.address` and `grpc.server.port` (default `9090`) with `ProtoReflectionServiceV1`.

## 6. Automated Test Results

Executed `mvn clean verify` (JUnit 5 + `InProcessServerBuilder` / `InProcessChannelBuilder` + generated blocking & async stubs):

```text
Test set: at.tgm.floodmonitor.ApiIntegrationTest                 -> Tests run: 23, Failures: 0, Errors: 0
Test set: at.tgm.floodmonitor.grpc.FloodMonitorGrpcIntegrationTest -> Tests run: 16, Failures: 0, Errors: 0
Test set: at.tgm.floodmonitor.grpc.FloodMonitorMapperTest        -> Tests run: 3,  Failures: 0, Errors: 0
Test set: at.tgm.floodmonitor.SimulationTest                     -> Tests run: 8,  Failures: 0, Errors: 0
Total: 50 tests passed, 0 failures, 0 errors.
```

## 7. Python CLI Client & Live End-to-End Verification

- Built `client/flood_monitor_client.py` using:
  - Generated blocking stub (`grpc.insecure_channel`) reusing a single channel for unary RPCs with a finite deadline (`--deadline`, default `5.0s`).
  - Generated async stub (`grpc.aio.insecure_channel`) for `SubscribeMeasurements` with both `--timeout` and Ctrl+C cancellation without stopping the server.
- Verified live end-to-end execution against `java -jar target/floodmonitor-grpc-1.0.0.jar --simulation.interval=1500`:

```text
=== 1. ListStations (all) ===
Found 3 station(s):
[ST-001] Wien Nussdorf (River: Donau, ACTIVE)
  Location:   lat=48.2590, lon=16.3670
  Thresholds: normal=250.0 cm, warning=320.0 cm, critical=400.0 cm
[ST-002] Krems Stein (River: Donau, ACTIVE)
...
=== 3. GetLatestMeasurement (ST-001) ===
[ST-001] 2026-12-01T13:45:14.416161Z | water=265.1 cm | flow=636.2 m3/s | rain=3.3 mm/h | temp=13.9 C | battery=94.26% | status=ONLINE | warning=NORMAL
...
=== 5. ListAlerts ===
Active flood alerts (2):
[ST-002] 2026-12-01T13:45:14.416161Z | water=358.3 cm | flow=859.9 m3/s | rain=4.0 mm/h | temp=19.4 C | battery=94.26% | status=ONLINE | warning=WARNING
[ST-003] 2026-12-01T13:45:14.416161Z | water=329.2 cm | flow=790.1 m3/s | rain=24.3 mm/h | temp=15.2 C | battery=94.26% | status=ONLINE | warning=CRITICAL
=== 6. SubscribeMeasurements (ST-001, async stub) ===
[ST-001] 2026-12-01T13:45:15.928403Z | water=265.5 cm | flow=637.2 m3/s | rain=4.2 mm/h | temp=14.3 C | battery=94.24% | status=ONLINE | warning=NORMAL
[ST-001] 2026-12-01T13:45:17.434560Z | water=266.5 cm | flow=639.6 m3/s | rain=6.0 mm/h | temp=14.7 C | battery=94.22% | status=ONLINE | warning=NORMAL
Received 2 live measurement(s); cancelled subscription cleanly.
```

Error handling verified live:
- `station ST-999` -> `ERROR [NOT_FOUND]: Resource not found - Station ST-999 wurde nicht gefunden`
- `history ST-001 --limit 0` -> `ERROR [INVALID_ARGUMENT]: Invalid request parameters - limit muss zwischen 1 und 1000 liegen`

## 8. Problems Encountered & Solutions

1. **`google/protobuf/timestamp.proto: File not found` when invoking `grpc_tools.protoc.main()` from Python**
   - *Cause*: Calling `grpc_tools.protoc.main(args)` directly in a script does not automatically append `grpc_tools`'s bundled `_proto` directory (unlike `python -m grpc_tools.protoc`).
   - *Solution*: Resolved `Path(grpc_tools.__file__).resolve().parent / "_proto"` in `client/generate_proto.py` and passed it via `-I`.
2. **Spring Boot startup delay before gRPC port `9090` is ready**
   - *Cause*: During automated end-to-end testing, invoking the Python client immediately after launching the JAR resulted in `UNAVAILABLE` (connection refused) because Spring Boot initializes the context before `SmartLifecycle.start()` binds Netty.
   - *Solution*: Wait until TCP port `9090` accepts connections before running client commands; the Python client also reports `UNAVAILABLE` cleanly with an actionable hint.
3. **Python keyword collision with proto field `from`**
   - *Cause*: `ListMeasurementsRequest` contains a field named `from` (a reserved keyword in Python).
   - *Solution*: Accessed it safely via `getattr(req, "from").CopyFrom(from_ts)` (with fallback to `from_`).
4. **Default limit consistency between REST and gRPC**
   - *Cause*: In `DEZSYS_GK71_FLOODMONITOR_REST`, `StationController` defaulted `limit` to `100` while `MonitorService` fell back to `MAX_LIMIT` (`1000`).
   - *Solution*: Standardized `MonitorService.DEFAULT_LIMIT = 100` in the service layer so both REST and gRPC apply identical default limit semantics.

## 9. Backward-Compatible Contract Evolution

To demonstrate safe Protobuf schema evolution (tracked in a dedicated Git commit):
- Added `optional int32 total_count = 2;` to `ListStationsResponse` using a brand-new field number (`2`) without modifying or renumbering field `1` (`repeated Station stations = 1;`).
- **Why this is backward-compatible**:
  - Older clients that only know field `1` safely ignore unknown field `2` during Protobuf wire deserialization.
  - Newer clients communicating with older servers receive `hasTotalCount() == false` (presence-aware) and can fall back to `stations.size()`.
- Covered by an automated integration test verifying both `stations` and `total_count`.
