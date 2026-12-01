"""Generate Python Protocol Buffer and gRPC stub modules from src/main/proto/flood_monitor.proto."""

from pathlib import Path
import sys
import grpc_tools
from grpc_tools import protoc


def generate() -> int:
    client_dir = Path(__file__).resolve().parent
    repo_root = client_dir.parent
    proto_dir = repo_root / "src" / "main" / "proto"
    proto_file = proto_dir / "flood_monitor.proto"
    out_dir = client_dir / "generated"
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "__init__.py").touch(exist_ok=True)

    well_known_protos = Path(grpc_tools.__file__).resolve().parent / "_proto"

    args = [
        "grpc_tools.protoc",
        f"-I{proto_dir}",
        f"-I{well_known_protos}",
        f"--python_out={out_dir}",
        f"--grpc_python_out={out_dir}",
        str(proto_file),
    ]
    exit_code = protoc.main(args)
    if exit_code != 0:
        print(f"protoc failed with exit code {exit_code}", file=sys.stderr)
        return exit_code

    print(f"Generated Python gRPC stubs in {out_dir}")
    return 0


if __name__ == "__main__":
    raise SystemExit(generate())
