# Documentation of AI Prompts Used

In accordance with the assessment requirements, the AI assistance used during the development of `DEZSYS_GK72_FLOODMONITOR_GRPC` is documented below.

## Prompt Summary

1. **Full Exercise Implementation Request**
   - *Prompt*: Provided the complete `DEZSYS_GK72_FLOODMONITOR_GRPC` specification, referenced the course's `DEZSYS_GK_HELLOWORLD_GRPC` repository and previous `DEZSYS_GK71_FLOODMONITOR_REST` project, and requested a complete implementation with a new GitHub repository, build-integrated Protobuf/gRPC code generation, Java server, Python CLI client (blocking + async streaming), automated in-process gRPC tests, documentation (`README.md`, `LOG.md`, `CHEATSHEET.md`, REST comparison), and a backward-compatible contract evolution commit.
2. **Verification & Refinement**
   - All generated code, Maven builds (`mvn clean verify`), 50 JUnit tests, Python stub generation, and live Java-server ↔ Python-client end-to-end runs were executed and verified locally.
   - Issues encountered during verification (such as `grpc_tools._proto` include path for `google/protobuf/timestamp.proto` and Python keyword handling for the `from` field) were resolved and documented in `LOG.md`.
