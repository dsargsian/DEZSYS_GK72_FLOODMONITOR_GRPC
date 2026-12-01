# Cheatsheet — DEZSYS_GK72_FLOODMONITOR_GRPC (Questions & Answers)

## 1. What is gRPC, and how does its communication model differ from the REST interface in the previous exercise?

**gRPC** (gRPC Remote Procedure Calls) is a high-performance, open-source RPC framework originally developed by Google. A client application can directly call methods on a server application on a different machine as if it were a local object, using strongly typed service contracts defined in `.proto` files and binary Protocol Buffers serialization over HTTP/2.

**Differences from our previous REST interface (`DEZSYS_GK71_FLOODMONITOR_REST`):**
- **Resource-oriented vs. Action/Procedure-oriented**: REST models resources via URIs (`/api/v1/stations/{id}`) and standard HTTP verbs (`GET`, `POST`, `PATCH`, `DELETE`). gRPC models typed remote procedures (`GetStation`, `ListMeasurements`, `SubscribeMeasurements`).
- **Serialization**: Our REST API used text-based JSON and XML with content negotiation; gRPC uses compact binary Protocol Buffers by default.
- **Streaming**: REST required client polling for live updates; gRPC natively supports server-streaming, client-streaming, and bidirectional streaming over a single persistent HTTP/2 connection.
- **Code generation**: REST clients manually construct HTTP requests/URLs (or use OpenAPI generators); gRPC generates strongly typed client stubs and server base classes directly from `.proto` contracts across languages (Java server ↔ Python client).

*Sources:*
- gRPC Official Documentation — Introduction to gRPC: https://grpc.io/docs/what-is-grpc/introduction/
- Fielding, R. T. (2000), *Architectural Styles and the Design of Network-based Software Architectures* (Chapter 5, REST): https://ics.uci.edu/~fielding/pubs/dissertation/rest_arch_style.htm

---

## 2. What role does HTTP/2 play in gRPC?

gRPC uses **HTTP/2** (RFC 9113) as its transport protocol. Key HTTP/2 features that power gRPC include:
- **Multiplexing**: Multiple concurrent RPCs and streams share a single TCP connection without HTTP/1.1 head-of-line blocking at the application layer.
- **Binary framing**: Messages are split into binary frames (`HEADERS`, `DATA`), enabling efficient parsing and native streaming.
- **Header compression (HPACK)**: Reduces overhead of repetitive metadata headers across calls.
- **Full-duplex bidirectional streaming & flow control**: Allows both client and server to send frames independently with per-stream flow control windows.
- **HTTP/2 Trailers**: gRPC transmits the final `grpc-status` and `grpc-message` in trailing `HEADERS` frames after all `DATA` frames—essential because a streaming RPC can fail *after* initial response headers (`200 OK`) have already been sent.

*Sources:*
- gRPC over HTTP2 Protocol Specification: https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md
- RFC 9113 — HTTP/2: https://www.rfc-editor.org/rfc/rfc9113

---

## 3. What are Protocol Buffers, and what is the purpose of a `.proto` file?

**Protocol Buffers (Protobuf)** is a language-neutral, platform-neutral, extensible mechanism for serializing structured data into a compact binary wire format.

A **`.proto` file** is the single source of truth (interface definition language / IDL) that defines:
- **Data structures** (`message`, `enum`, nested types, well-known types like `google.protobuf.Timestamp`),
- **Field numbers and types** that govern binary wire encoding,
- **Service contracts** (`service` and `rpc` methods with their request/response types and streaming modifiers),
- **Package & language options** (`package floodmonitor.v1;`, `java_package`, `java_multiple_files`).

The `protoc` compiler reads `.proto` files to generate interoperable code for Java, Python, Go, C++, etc.

*Sources:*
- Protocol Buffers Documentation — Overview: https://protobuf.dev/overview/
- Protocol Buffers Language Guide (proto3): https://protobuf.dev/programming-guides/proto3/

---

## 4. Which parts of the Java code are generated, and which parts must developers implement?

**Generated automatically by `protoc` + `protoc-gen-grpc-java` (in `target/generated-sources/protobuf/`):**
- Immutable **message classes** and **Builders** (`Station`, `Measurement`, `ListStationsRequest`, etc.) with binary serialization/deserialization (`toByteArray`, `parseFrom`).
- **Enum classes** (`WarningLevel`, `StationStatus`).
- **Service descriptor & base class** (`FloodMonitorServiceGrpc.FloodMonitorServiceImplBase`) containing stubbed RPC methods.
- **Client stubs** (`FloodMonitorServiceBlockingStub`, `FloodMonitorServiceStub`, `FloodMonitorServiceFutureStub`).

**Implemented by developers:**
- **Service implementation** subclassing `*ImplBase` (`FloodMonitorGrpcService`), validating requests and delegating to business services.
- **Domain model & mappers** (`FloodMonitorMapper`) keeping domain classes decoupled from transport DTOs.
- **Error handling** (`GrpcErrorMapper`, `GrpcExceptionInterceptor`).
- **Streaming/subscription management** (`MeasurementSubscriptionManager`).
- **Server bootstrap & lifecycle** (`GrpcServerLifecycle` with `NettyServerBuilder`) and **automated tests**.

*Sources:*
- gRPC Java Basics Tutorial: https://grpc.io/docs/languages/java/basics/
- Protocol Buffers Java Generated Code Guide: https://protobuf.dev/reference/java/java-generated/

---

## 5. How do unary, server-streaming, client-streaming, and bidirectional-streaming RPCs differ?

| RPC Type | `.proto` Signature | Communication Pattern | Example |
|---|---|---|---|
| **Unary** | `rpc GetStation(Req) returns (Resp)` | 1 request → 1 response (like a standard function call) | `GetStation`, `ListAlerts` |
| **Server Streaming** | `rpc Subscribe(Req) returns (stream Resp)` | 1 request → stream of 0..N responses until server completes or client cancels | `SubscribeMeasurements` |
| **Client Streaming** | `rpc Upload(stream Req) returns (Resp)` | Stream of 0..N requests → 1 summary response | Bulk sensor ingestion |
| **Bidirectional Streaming** | `rpc Chat(stream Req) returns (stream Resp)` | Independent read/write streams in both directions concurrently | Live control + telemetry |

*Sources:*
- gRPC Core Concepts — RPC Life Cycle: https://grpc.io/docs/what-is-grpc/core-concepts/

---

## 6. Why must Protocol Buffer field numbers remain stable?

In the Protobuf binary wire format, **field names are not transmitted**—only the numeric **field tags** (field number + wire type) identify each field. Therefore:
- Changing a field's number breaks wire compatibility between existing clients and servers (old data is misinterpreted or dropped).
- Reusing a deleted field's number for a different field causes silent data corruption or decoding errors when reading older messages.
- To retire a field safely, its number (and name) should be marked with `reserved`.
- Field numbers `1–15` use only 1 byte on the wire and should be reserved for frequently occurring fields.

*Sources:*
- Protocol Buffers Encoding Guide: https://protobuf.dev/programming-guides/encoding/
- Protocol Buffers Best Practices — Updating a Message Type: https://protobuf.dev/programming-guides/proto3/#updating

---

## 7. How do an omitted scalar field and a field containing its default value differ? How can field presence be represented?

In proto3, **implicit-presence scalar fields** (e.g., `bool is_active = 2;`) do not serialize default values (`false`, `0`, `""`) onto the wire; the receiver cannot tell whether the sender explicitly set `is_active = false` or omitted the field entirely.

**Representing explicit field presence in proto3:**
1. **`optional` keyword (recommended in proto3 >= 3.15)**: e.g., `optional bool is_active = 2;` generates `hasIsActive()` in Java and `HasField("is_active")` in Python, allowing `omitted` vs. `false` to be distinguished.
2. **Wrapper types**: `google.protobuf.BoolValue`, `Int32Value`, `StringValue` (message fields always track presence).
3. **`oneof` blocks**: A single-field `oneof` tracks whether the field was set.
4. **Message fields** (such as `google.protobuf.Timestamp`): Message fields inherently have explicit presence (`hasFrom()`, `hasTo()`).

*Sources:*
- Protocol Buffers Field Presence Guide: https://protobuf.dev/programming-guides/field_presence/

---

## 8. How do gRPC status codes differ from HTTP status codes?

- **Transport vs. RPC semantics**: HTTP status codes (e.g., `200`, `400`, `404`, `500`) represent HTTP-level request outcomes sent in response headers *before* the body. gRPC defines a fixed set of **17 canonical RPC status codes** (`OK`, `CANCELLED`, `INVALID_ARGUMENT`, `DEADLINE_EXCEEDED`, `NOT_FOUND`, `RESOURCE_EXHAUSTED`, `UNAVAILABLE`, `INTERNAL`, etc.).
- **Delivered in HTTP/2 Trailers**: In gRPC, the HTTP status is typically `200 OK` even if the RPC fails; the real gRPC status (`grpc-status`) and description (`grpc-message`) arrive in HTTP/2 trailers when the call finishes—allowing server-streaming calls to report errors mid-stream.
- **Richer RPC semantics**: gRPC natively distinguishes `DEADLINE_EXCEEDED`, `CANCELLED`, `FAILED_PRECONDITION`, and `RESOURCE_EXHAUSTED`, which have no exact 1-to-1 HTTP equivalents.

*Sources:*
- gRPC Status Codes Documentation: https://grpc.io/docs/guides/status-codes/

---

## 9. What are deadlines and cancellation, and why are they important for long-running streams?

- **Deadline**: An absolute point in time (or relative timeout converted to an absolute timestamp and propagated in the `grpc-timeout` header) by which an RPC must complete. If exceeded, both client and server abort with `DEADLINE_EXCEEDED`.
- **Cancellation**: An explicit signal from the client (or server) aborting an in-progress RPC (`RST_STREAM` in HTTP/2), resulting in `CANCELLED`.

**Why they are critical for long-running streams:**
- Without cancellation hooks (`setOnCancelHandler` / `Context` listener), disconnected clients would leak server-side subscriptions, memory buffers, and threads indefinitely.
- Deadlines bound resource usage and prevent hanging unary calls or zombie streams when a network peer stalls.

*Sources:*
- gRPC Deadlines Guide: https://grpc.io/docs/guides/deadlines/
- gRPC Cancellation Guide: https://grpc.io/docs/guides/cancellation/

---

## 10. What are the responsibilities of a channel, a stub, and a server interceptor?

- **Channel (`ManagedChannel` / `grpc.Channel`)**: Represents a virtual connection to a gRPC server endpoint. It manages underlying HTTP/2 TCP connections, connection pooling, keepalive, name resolution, load balancing, and TLS. Channels are expensive to create and should be **reused** across calls and shut down cleanly on exit.
- **Stub**: Generated, lightweight, thread-safe client wrapper bound to a channel that exposes typed RPC methods (blocking, async, or future stubs). Multiple stubs can share one channel.
- **Server Interceptor (`ServerInterceptor`)**: Cross-cutting middleware invoked before/around service handlers for every incoming RPC—used for centralized error mapping (`GrpcExceptionInterceptor`), authentication/authorization, logging, metrics, and tracing without duplicating code in each RPC method.

*Sources:*
- gRPC Core Concepts & Performance Best Practices: https://grpc.io/docs/guides/performance/
- gRPC Java Interceptors: https://grpc.io/docs/languages/java/basics/

---

## 11. Why is a native gRPC service not consumed from browser JavaScript in exactly the same way as a REST endpoint?

Standard browser APIs (`fetch`, `XMLHttpRequest`) **do not expose low-level HTTP/2 framing or HTTP/2 trailing headers (`grpc-status`, `grpc-message`)** to JavaScript, nor do they allow full-duplex bidirectional streaming over HTTP/2 frames. Because native gRPC relies on HTTP/2 trailers to convey RPC status codes and binary length-prefixed frames, browsers cannot speak native gRPC directly.

**Workarounds:**
1. **gRPC-Web**: A browser-compatible protocol variant that encodes trailers into the response body and uses a translation proxy (such as **Envoy**) to convert HTTP/1.1 or HTTP/2 gRPC-Web requests into native gRPC.
2. **REST/JSON Adapter (or gRPC-Gateway)**: Expose a parallel REST endpoint (as retained on port `8080` in this project) sharing the same service layer.

*Sources:*
- gRPC-Web Architecture & Rationale: https://grpc.io/docs/platforms/web/basics/
- Envoy gRPC-Web Filter: https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/grpc_web_filter

---

## 12. What must change when a new RPC is added to this project?

1. **Contract (`src/main/proto/flood_monitor.proto`)**: Add the new `rpc` declaration and its request/response `message` definitions.
2. **Code Generation**: Run `mvn clean verify` (regenerates Java messages, `*ImplBase`, and stubs) and `python client/generate_proto.py` (regenerates Python `*_pb2.py` and `*_pb2_grpc.py`).
3. **Domain/Service Layer** (`MonitorService`, `WarningService`, etc.): Add or reuse the underlying business method if not already present.
4. **Mapper (`FloodMonitorMapper`)**: Add conversion methods for any new domain/Protobuf types.
5. **gRPC Service (`FloodMonitorGrpcService`)**: Override the new RPC method, validate inputs, delegate to the service layer, and send the response via `responseObserver`.
6. **Client (`client/flood_monitor_client.py`)**: Add a CLI subcommand calling the new generated stub method.
7. **Automated Tests (`FloodMonitorGrpcIntegrationTest`)**: Add in-process integration tests covering happy paths and error cases.

*Sources:*
- gRPC Java Quickstart — Updating a gRPC Service: https://grpc.io/docs/languages/java/quickstart/#update-a-grpc-service

---

## 13. Is gRPC always faster or more suitable than REST? Explain which workload and measurement conditions matter.

**No — gRPC is not always faster or more suitable than REST.**

**When gRPC excels:**
- High-throughput internal microservice-to-microservice communication with persistent HTTP/2 connections.
- Large or frequent structured payloads where binary Protobuf serialization and smaller wire size significantly reduce CPU and bandwidth compared to JSON/XML.
- Streaming workloads (live telemetry, event feeds) where polling REST endpoints adds high latency and overhead.
- Polyglot teams needing strict, build-checked contracts across languages.

**When REST may be equal or more suitable:**
- **Public web APIs and browser clients**: Native browser support (`fetch`), human-readable payloads, and easy debugging with `curl` or browser DevTools.
- **HTTP caching / CDN workloads**: REST `GET` responses integrate natively with HTTP caches (`ETag`, `Cache-Control`, CDNs), whereas gRPC uses HTTP `POST` and bypasses standard HTTP caching.
- **Low-volume or short-lived connections**: If a client opens a new connection per request, TCP/TLS handshake latency dominates and negates Protobuf serialization gains.
- **Measurement conditions that matter**: Connection reuse (warm vs. cold channels), payload size, concurrency/multiplexing level, serialization complexity, TLS overhead, and network RTT.

*Sources:*
- gRPC Performance Benchmarks & Best Practices: https://grpc.io/docs/guides/performance/
- Microsoft Architecture Guide — Compare gRPC services with HTTP APIs: https://learn.microsoft.com/en-us/aspnet/core/grpc/comparison
