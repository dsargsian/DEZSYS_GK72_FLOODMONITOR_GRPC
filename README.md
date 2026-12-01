# DEZSYS_GK72_FLOODMONITOR_GRPC

Flood Early-Warning System extended with a **gRPC + Protocol Buffers** middleware interface (Java server + Python CLI client), reusing the domain model, repositories, simulation, warning-level calculation, and parallel REST interface from `DEZSYS_GK71_FLOODMONITOR_REST`.

## Architecture

```mermaid
flowchart LR
    PyClient["Python CLI Client\n(Blocking + Async Stubs)"] -->|HTTP/2 + Protobuf :9090| GrpcServer["Netty Shaded gRPC Server\n+ Reflection + Error Interceptor"]
    RestClient["Web / REST Clients"] -->|HTTP/1.1 JSON/XML :8080| RestCtrl["StationController (REST)"]

    GrpcServer --> GrpcSvc["FloodMonitorGrpcService"]
    GrpcSvc --> Mapper["FloodMonitorMapper"]
    GrpcSvc --> SubMgr["MeasurementSubscriptionManager\n(Bounded Queue per Subscriber)"]
    GrpcSvc --> MonitorSvc["MonitorService"]
    RestCtrl --> MonitorSvc

    MonitorSvc --> WarnSvc["WarningService\n(Thresholds + Staleness)"]
    MonitorSvc --> Repo["MonitorRepository\n(Thread-Safe In-Memory + Listeners)"]
    SimJobs["MonitorJobs (@Scheduled)"] --> SimSvc["SimulationService"]
    SimSvc --> Repo
    Repo -->|Live Events| SubMgr
```

### Package & Module Separation

| Layer | Location | Responsibility |
|---|---|---|
| gRPC Contract | `src/main/proto/flood_monitor.proto` | Versioned `floodmonitor.v1` service & message schema |
| Domain Model | `at.tgm.floodmonitor.model` | Pure domain records/enums (`Station`, `Location`, `Measurement`, `WarningLevel`, `StationStatus`) |
| Repository | `at.tgm.floodmonitor.repository` | Thread-safe station/measurement storage and live measurement listener dispatch |
| Business Logic | `at.tgm.floodmonitor.service` | `MonitorService`, `SimulationService`, `WarningService`, `MonitorJobs` |
| Mapper | `at.tgm.floodmonitor.grpc.mapper` | `FloodMonitorMapper` (domain ↔ Protobuf, preserving `Instant` nanos and enums) |
| Error Handling | `at.tgm.floodmonitor.grpc.error` | `GrpcErrorMapper` & `GrpcExceptionInterceptor` (centralized, sanitized status codes) |
| gRPC Server & Streaming | `at.tgm.floodmonitor.grpc` | `FloodMonitorGrpcService`, `MeasurementSubscriptionManager`, `GrpcServerLifecycle` |
| Parallel REST Layer | `at.tgm.floodmonitor.controller` | Existing REST API sharing the same `MonitorService` and `MonitorRepository` |
| Python Client | `client/` | CLI client using blocking stubs (unary) and `grpc.aio` async stubs (streaming) |

## Quick Start

### 1. Build & Run All Automated Tests (Java)

Protobuf and gRPC Java code generation is integrated into Maven (`protobuf-maven-plugin` + `os-maven-plugin`). A clean checkout builds without manually running `protoc`:

```powershell
mvn clean verify
```

### 2. Start the gRPC (+ REST) Server

Default ports: **gRPC `9090`**, **REST `8080`**. Both address and port are configurable via properties or CLI flags:

```powershell
java -jar target/floodmonitor-grpc-1.0.0.jar
```

Custom configuration example:

```powershell
java -jar target/floodmonitor-grpc-1.0.0.jar `
  --grpc.server.address=127.0.0.1 `
  --grpc.server.port=9090 `
  --simulation.interval=2000 `
  --measurements.stale-after=PT2M `
  --grpc.stream.queue-capacity=64
```

### 3. Set Up and Run the Python Client

```powershell
python -m venv client\.venv
client\.venv\Scripts\python.exe -m pip install -r client\requirements.txt
client\.venv\Scripts\python.exe client\generate_proto.py
```

Run individual commands (reusing a finite deadline, default `5.0s`):

```powershell
# List all stations / filter with presence-aware flags
client\.venv\Scripts\python.exe client\flood_monitor_client.py stations
client\.venv\Scripts\python.exe client\flood_monitor_client.py stations --river Donau --active true
client\.venv\Scripts\python.exe client\flood_monitor_client.py stations --active false

# Single station & latest measurement
client\.venv\Scripts\python.exe client\flood_monitor_client.py station ST-001
client\.venv\Scripts\python.exe client\flood_monitor_client.py latest ST-001

# Historical measurements with filters
client\.venv\Scripts\python.exe client\flood_monitor_client.py history ST-001 --limit 10 --warning-level WARNING

# Active flood alerts
client\.venv\Scripts\python.exe client\flood_monitor_client.py alerts --river Donau

# Live server-streaming subscription (async stub; Ctrl+C or --timeout cancels cleanly)
client\.venv\Scripts\python.exe client\flood_monitor_client.py subscribe ST-001 --timeout 30

# Full end-to-end demo (reuses one blocking channel + one async channel)
client\.venv\Scripts\python.exe client\flood_monitor_client.py demo --station ST-001

# Interactive shell (reuses a single gRPC channel across all commands)
client\.venv\Scripts\python.exe client\flood_monitor_client.py interactive
```

Target a non-default server address/port:

```powershell
client\.venv\Scripts\python.exe client\flood_monitor_client.py --host 127.0.0.1 --port 9090 --deadline 3.0 stations
```

## gRPC API Contract (`floodmonitor.v1.FloodMonitorService`)

| RPC | Type | Request Filters / Fields | Response |
|---|---|---|---|
| `ListStations` | Unary | `optional river`, `optional is_active`, `optional warning_level` | `ListStationsResponse` (`stations`, `optional total_count`) |
| `GetStation` | Unary | `station_id` (required) | `Station` |
| `GetLatestMeasurement` | Unary | `station_id` (required) | `Measurement` |
| `ListMeasurements` | Unary | `station_id` (required), `from`, `to`, `optional limit` (1..1000, default 100), `optional warning_level` | `ListMeasurementsResponse` |
| `ListAlerts` | Unary | `optional river`, `optional warning_level` (`WARNING` or `CRITICAL`) | `ListAlertsResponse` |
| `SubscribeMeasurements` | Server Streaming | `station_id` (required), `optional warning_level` | `stream Measurement` |

### Presence Semantics & Enums

- `optional bool is_active` in `ListStationsRequest` uses proto3 explicit presence so an omitted filter returns both active and inactive stations, while `is_active = false` returns only inactive stations.
- `WARNING_LEVEL_UNSPECIFIED (0)` means no concrete enum value was supplied (rejected with `INVALID_ARGUMENT` if explicitly sent as a filter).
- `WARNING_LEVEL_UNKNOWN (4)` is a domain state: station is inactive, offline, has no measurement, or its latest measurement is older than `measurements.stale-after` (default `PT2M` = 2 minutes).

### Error Handling & Slow-Client Strategy

All exceptions are mapped centrally by `GrpcExceptionInterceptor` + `GrpcErrorMapper` without leaking stack traces:

- `INVALID_ARGUMENT`: blank `station_id`, `from > to`, `limit < 1` or `limit > 1000`, `UNSPECIFIED` or invalid alert filter.
- `NOT_FOUND`: unknown `station_id` or no measurement exists for the station.
- `DEADLINE_EXCEEDED`: client deadline expired.
- `CANCELLED`: client cancelled the call/stream.
- `RESOURCE_EXHAUSTED`: slow-client bounded queue (`grpc.stream.queue-capacity`, default `64`) overflowed; subscription is removed and terminated cleanly.
- `UNAVAILABLE`: server unavailable or shutting down.
- `INTERNAL`: unexpected server failure (generic message only).

## Inspection Examples (`grpcurl`)

gRPC Server Reflection (`ProtoReflectionServiceV1`) is enabled on port `9090`:

```bash
# List all registered services
grpcurl -plaintext localhost:9090 list

# Describe FloodMonitorService
grpcurl -plaintext localhost:9090 describe floodmonitor.v1.FloodMonitorService

# List all stations
grpcurl -plaintext -d '{}' localhost:9090 floodmonitor.v1.FloodMonitorService/ListStations

# Filter inactive stations (explicit false)
grpcurl -plaintext -d '{"is_active": false}' localhost:9090 floodmonitor.v1.FloodMonitorService/ListStations

# Get latest measurement for ST-001
grpcurl -plaintext -d '{"station_id": "ST-001"}' localhost:9090 floodmonitor.v1.FloodMonitorService/GetLatestMeasurement

# Subscribe to live measurements for ST-001
grpcurl -plaintext -d '{"station_id": "ST-001"}' localhost:9090 floodmonitor.v1.FloodMonitorService/SubscribeMeasurements
```

## Further Documentation

- [LOG.md](LOG.md) — Step-by-step implementation log, outputs, problems & solutions, and backward-compatible contract evolution.
- [CHEATSHEET.md](CHEATSHEET.md) — Answers to all 13 conceptual questions with source references.
- [docs/REST_VS_GRPC.md](docs/REST_VS_GRPC.md) — Reasoned comparison with `DEZSYS_GK71_FLOODMONITOR_REST` and browser/gRPC-Web analysis.
- [docs/AI-PROMPTS.md](docs/AI-PROMPTS.md) — Documentation of AI prompts used.
