# Comparison: REST (`DEZSYS_GK71_FLOODMONITOR_REST`) vs. gRPC (`DEZSYS_GK72_FLOODMONITOR_GRPC`)

Both communication layers coexist in this project and share the exact same `MonitorService`, `WarningService`, `SimulationService`, and `MonitorRepository`.

## Side-by-Side Comparison

| Criterion | REST (`DEZSYS_GK71`, Port `8080`) | gRPC (`DEZSYS_GK72`, Port `9090`) |
|---|---|---|
| **Protocol** | HTTP/1.1 | HTTP/2 (multiplexed, binary framing, trailers) |
| **Contract** | OpenAPI (`openapi.json`, optional/external) | `flood_monitor.proto` (mandatory, compiled into code) |
| **Payload Format** | JSON & XML (text, human-readable) | Protocol Buffers (compact binary) |
| **Live Updates** | Client polling (`GET /measurements/latest` every N seconds) | Native server-streaming RPC (`SubscribeMeasurements`) |
| **Presence Semantics** | Query params omitted vs. `?isActive=false` | Proto3 `optional bool is_active` (`hasIsActive()`) |
| **Error Reporting** | HTTP status codes (`400`, `404`, `500`) + JSON/XML `ApiError` body | Canonical gRPC status codes (`INVALID_ARGUMENT`, `NOT_FOUND`, `RESOURCE_EXHAUSTED`) in HTTP/2 trailers |
| **Deadlines & Cancellation** | HTTP client timeouts; no standard mid-stream cancellation contract | First-class propagated deadlines (`grpc-timeout`) & cancellation hooks |
| **Browser Support** | Native (`fetch` / jQuery web client works directly) | Not native (requires gRPC-Web + Envoy proxy or REST adapter) |
| **Tooling & Debugging** | Browser DevTools, `curl`, Postman | `grpcurl` (via Server Reflection), Postman gRPC, BloomRPC |

## Why Browsers Cannot Directly Use Native gRPC

Ordinary browser JavaScript (`fetch`, `XMLHttpRequest`) cannot access raw HTTP/2 frames or HTTP/2 trailing headers (`grpc-status`, `grpc-message`). Native gRPC depends on HTTP/2 trailers to signal RPC completion status after streaming `DATA` frames.

In this project, the existing browser web client remains functional via the parallel REST interface on port `8080`, while polyglot backend/CLI consumers (like our Python client) connect directly to the native gRPC server on port `9090`. For direct browser-to-gRPC consumption in production, **gRPC-Web** with an **Envoy** proxy translates browser HTTP requests into native gRPC calls.

## Summary Recommendation for Flood Monitor

- Use **gRPC** for station-to-central telemetry ingestion, live alert streaming (`SubscribeMeasurements`), and cross-language backend services (Java ↔ Python).
- Retain **REST** for the browser dashboard and simple third-party HTTP integrations that benefit from human-readable JSON/XML and standard HTTP tooling.
