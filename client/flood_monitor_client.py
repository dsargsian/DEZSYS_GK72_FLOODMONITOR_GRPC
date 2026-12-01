"""Command-line gRPC client for DEZSYS_GK72_FLOODMONITOR_GRPC.

Uses a generated blocking stub for unary RPCs (reusing a single channel) and a
generated asynchronous stub (grpc.aio) for live measurement subscriptions.
"""

from __future__ import annotations

import argparse
import asyncio
from datetime import datetime, timezone
from pathlib import Path
import shlex
import sys
from typing import Optional

import grpc
from google.protobuf.timestamp_pb2 import Timestamp

CLIENT_DIR = Path(__file__).resolve().parent
GENERATED_DIR = CLIENT_DIR / "generated"
if not (GENERATED_DIR / "flood_monitor_pb2.py").exists():
    from generate_proto import generate as _generate_proto

    if _generate_proto() != 0:
        raise SystemExit("Failed to generate Python gRPC stubs.")

sys.path.insert(0, str(GENERATED_DIR))
import flood_monitor_pb2 as pb2  # noqa: E402
import flood_monitor_pb2_grpc as pb2_grpc  # noqa: E402


WARNING_LEVEL_MAP = {
    "NORMAL": pb2.WARNING_LEVEL_NORMAL,
    "WARNING": pb2.WARNING_LEVEL_WARNING,
    "CRITICAL": pb2.WARNING_LEVEL_CRITICAL,
    "UNKNOWN": pb2.WARNING_LEVEL_UNKNOWN,
}

WARNING_LEVEL_NAMES = {
    pb2.WARNING_LEVEL_UNSPECIFIED: "UNSPECIFIED",
    pb2.WARNING_LEVEL_NORMAL: "NORMAL",
    pb2.WARNING_LEVEL_WARNING: "WARNING",
    pb2.WARNING_LEVEL_CRITICAL: "CRITICAL",
    pb2.WARNING_LEVEL_UNKNOWN: "UNKNOWN",
}

STATION_STATUS_NAMES = {
    pb2.STATION_STATUS_UNSPECIFIED: "UNSPECIFIED",
    pb2.STATION_STATUS_ONLINE: "ONLINE",
    pb2.STATION_STATUS_MAINTENANCE: "MAINTENANCE",
    pb2.STATION_STATUS_OFFLINE: "OFFLINE",
}


def parse_warning_level(value: Optional[str]) -> Optional[int]:
    if value is None:
        return None
    key = value.strip().upper()
    if key not in WARNING_LEVEL_MAP:
        raise ValueError(f"Invalid warning level '{value}'. Allowed: NORMAL, WARNING, CRITICAL, UNKNOWN")
    return WARNING_LEVEL_MAP[key]


def parse_bool_flag(value: Optional[str]) -> Optional[bool]:
    if value is None:
        return None
    normalized = value.strip().lower()
    if normalized in ("true", "1", "yes"):
        return True
    if normalized in ("false", "0", "no"):
        return False
    raise ValueError(f"Invalid boolean value '{value}'. Use 'true' or 'false'.")


def parse_iso_timestamp(value: Optional[str]) -> Optional[Timestamp]:
    if value is None:
        return None
    normalized = value.strip()
    if normalized.endswith("Z"):
        normalized = normalized[:-1] + "+00:00"
    dt = datetime.fromisoformat(normalized)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    ts = Timestamp()
    ts.FromDatetime(dt.astimezone(timezone.utc))
    return ts


def format_timestamp(ts: Timestamp) -> str:
    if ts.seconds == 0 and ts.nanos == 0:
        return "-"
    dt = ts.ToDatetime(tzinfo=timezone.utc)
    return dt.isoformat().replace("+00:00", "Z")


def print_station(station: pb2.Station) -> None:
    state = "ACTIVE" if station.is_active else "INACTIVE"
    print(
        f"[{station.id}] {station.name} (River: {station.river}, {state})\n"
        f"  Location:   lat={station.location.latitude:.4f}, lon={station.location.longitude:.4f}\n"
        f"  Thresholds: normal={station.normal_water_level:.1f} cm, "
        f"warning={station.warning_water_level:.1f} cm, "
        f"critical={station.critical_water_level:.1f} cm"
    )


def print_measurement(m: pb2.Measurement) -> None:
    status_name = STATION_STATUS_NAMES.get(m.status, f"UNKNOWN({m.status})")
    warn_name = WARNING_LEVEL_NAMES.get(m.warning_level, f"UNKNOWN({m.warning_level})")
    print(
        f"[{m.station_id}] {format_timestamp(m.timestamp)} | "
        f"water={m.water_level:.1f} cm | flow={m.flow_rate:.1f} m3/s | "
        f"rain={m.rainfall:.1f} mm/h | temp={m.temperature:.1f} C | "
        f"battery={m.battery_level:.2f}% | status={status_name} | warning={warn_name}"
    )


def print_grpc_error(err: grpc.RpcError) -> None:
    code = err.code()
    details = err.details() or "No details provided"
    hints = {
        grpc.StatusCode.NOT_FOUND: "Resource not found",
        grpc.StatusCode.INVALID_ARGUMENT: "Invalid request parameters",
        grpc.StatusCode.DEADLINE_EXCEEDED: "Request timed out (deadline exceeded)",
        grpc.StatusCode.UNAVAILABLE: "gRPC server is unavailable (check host/port)",
        grpc.StatusCode.CANCELLED: "Call was cancelled",
        grpc.StatusCode.RESOURCE_EXHAUSTED: "Stream buffer overflow (client too slow)",
        grpc.StatusCode.INTERNAL: "Internal server error",
    }
    prefix = hints.get(code, f"gRPC error ({code.name})")
    print(f"ERROR [{code.name}]: {prefix} - {details}", file=sys.stderr)


class FloodMonitorClient:
    """Blocking unary client that reuses a single gRPC channel until closed."""

    def __init__(self, target: str, deadline_seconds: float) -> None:
        self.target = target
        self.deadline_seconds = deadline_seconds
        self._channel = grpc.insecure_channel(target)
        self._stub = pb2_grpc.FloodMonitorServiceStub(self._channel)

    def close(self) -> None:
        self._channel.close()

    def __enter__(self) -> "FloodMonitorClient":
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        self.close()

    def list_stations(
        self,
        river: Optional[str] = None,
        is_active: Optional[bool] = None,
        warning_level: Optional[int] = None,
    ) -> None:
        req = pb2.ListStationsRequest()
        if river is not None:
            req.river = river
        if is_active is not None:
            req.is_active = is_active
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self._stub.ListStations(req, timeout=self.deadline_seconds)
        if not resp.stations:
            print("No stations matched the given filter.")
            return
        print(f"Found {len(resp.stations)} station(s):")
        for st in resp.stations:
            print_station(st)

    def get_station(self, station_id: str) -> None:
        resp = self._stub.GetStation(
            pb2.GetStationRequest(station_id=station_id),
            timeout=self.deadline_seconds,
        )
        print_station(resp)

    def get_latest(self, station_id: str) -> None:
        resp = self._stub.GetLatestMeasurement(
            pb2.GetLatestMeasurementRequest(station_id=station_id),
            timeout=self.deadline_seconds,
        )
        print_measurement(resp)

    def list_measurements(
        self,
        station_id: str,
        from_ts: Optional[Timestamp] = None,
        to_ts: Optional[Timestamp] = None,
        limit: Optional[int] = None,
        warning_level: Optional[int] = None,
    ) -> None:
        req = pb2.ListMeasurementsRequest(station_id=station_id)
        if from_ts is not None:
            req.from_.CopyFrom(from_ts) if hasattr(req, "from_") else getattr(req, "from").CopyFrom(from_ts)
        if to_ts is not None:
            req.to.CopyFrom(to_ts)
        if limit is not None:
            req.limit = limit
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self._stub.ListMeasurements(req, timeout=self.deadline_seconds)
        if not resp.measurements:
            print(f"No historical measurements found for station '{station_id}'.")
            return
        print(f"Showing {len(resp.measurements)} measurement(s) for '{station_id}':")
        for m in resp.measurements:
            print_measurement(m)

    def list_alerts(
        self,
        river: Optional[str] = None,
        warning_level: Optional[int] = None,
    ) -> None:
        req = pb2.ListAlertsRequest()
        if river is not None:
            req.river = river
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self._stub.ListAlerts(req, timeout=self.deadline_seconds)
        if not resp.alerts:
            print("No active flood alerts.")
            return
        print(f"Active flood alerts ({len(resp.alerts)}):")
        for alert in resp.alerts:
            print_measurement(alert)


async def subscribe_measurements_async(
    target: str,
    station_id: str,
    warning_level: Optional[int] = None,
    timeout_seconds: Optional[float] = None,
    max_events: Optional[int] = None,
) -> None:
    """Subscribe to live measurements using the generated async gRPC stub."""
    req = pb2.SubscribeMeasurementsRequest(station_id=station_id)
    if warning_level is not None:
        req.warning_level = warning_level

    print(
        f"Subscribing to live measurements for station '{station_id}' on {target} "
        f"(Ctrl+C to cancel"
        + (f", timeout={timeout_seconds}s" if timeout_seconds else "")
        + ")..."
    )

    async with grpc.aio.insecure_channel(target) as channel:
        stub = pb2_grpc.FloodMonitorServiceStub(channel)
        call = stub.SubscribeMeasurements(req, timeout=timeout_seconds)
        count = 0
        try:
            async for measurement in call:
                count += 1
                print_measurement(measurement)
                if max_events is not None and count >= max_events:
                    call.cancel()
                    print(f"Received {count} live measurement(s); cancelled subscription cleanly.")
                    break
        except asyncio.CancelledError:
            call.cancel()
            print("\nSubscription cancelled cleanly by client.")
        except grpc.aio.AioRpcError as err:
            if err.code() == grpc.StatusCode.CANCELLED:
                print("Subscription cancelled cleanly.")
            elif err.code() == grpc.StatusCode.DEADLINE_EXCEEDED:
                print(f"Subscription ended cleanly after timeout ({timeout_seconds}s). Received {count} event(s).")
            else:
                print_grpc_error(err)


def run_subscribe(
    target: str,
    station_id: str,
    warning_level: Optional[int] = None,
    timeout_seconds: Optional[float] = None,
    max_events: Optional[int] = None,
) -> None:
    try:
        asyncio.run(
            subscribe_measurements_async(
                target=target,
                station_id=station_id,
                warning_level=warning_level,
                timeout_seconds=timeout_seconds,
                max_events=max_events,
            )
        )
    except KeyboardInterrupt:
        print("\nSubscription cancelled cleanly by user (server remains running).")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="flood_monitor_client.py",
        description="Python gRPC CLI client for FloodMonitorService",
    )
    parser.add_argument("--host", default="localhost", help="gRPC server host (default: localhost)")
    parser.add_argument("--port", type=int, default=9090, help="gRPC server port (default: 9090)")
    parser.add_argument("--deadline", type=float, default=5.0, help="Unary RPC deadline in seconds (default: 5.0)")

    sub = parser.add_subparsers(dest="command")

    p_stations = sub.add_parser("stations", help="List monitoring stations")
    p_stations.add_argument("--river", default=None, help="Filter by river name")
    p_stations.add_argument("--active", default=None, help="Filter by active status (true/false)")
    p_stations.add_argument("--warning-level", default=None, help="Filter by current warning level")

    p_station = sub.add_parser("station", help="Display one station by ID")
    p_station.add_argument("station_id", help="Station ID (e.g. ST-001)")

    p_latest = sub.add_parser("latest", help="Display the latest measurement for a station")
    p_latest.add_argument("station_id", help="Station ID (e.g. ST-001)")

    p_hist = sub.add_parser("history", help="Retrieve historical measurements with optional filters")
    p_hist.add_argument("station_id", help="Station ID (e.g. ST-001)")
    p_hist.add_argument("--from", dest="from_time", default=None, help="Start timestamp (ISO-8601 UTC)")
    p_hist.add_argument("--to", dest="to_time", default=None, help="End timestamp (ISO-8601 UTC)")
    p_hist.add_argument("--limit", type=int, default=None, help="Max results (1..1000, default 100)")
    p_hist.add_argument("--warning-level", default=None, help="Filter by warning level")

    p_alerts = sub.add_parser("alerts", help="Display current flood alerts (WARNING / CRITICAL)")
    p_alerts.add_argument("--river", default=None, help="Filter by river name")
    p_alerts.add_argument("--warning-level", default=None, help="Filter by WARNING or CRITICAL")

    p_sub = sub.add_parser("subscribe", help="Subscribe to live measurements (async stub)")
    p_sub.add_argument("station_id", help="Station ID (e.g. ST-001)")
    p_sub.add_argument("--warning-level", default=None, help="Optional warning level filter")
    p_sub.add_argument("--timeout", type=float, default=None, help="Optional subscription deadline in seconds")
    p_sub.add_argument("--max-events", type=int, default=None, help="Stop after receiving N measurements")

    p_demo = sub.add_parser("demo", help="Run a full unary + streaming walkthrough reusing channels")
    p_demo.add_argument("--station", default="ST-001", help="Station ID for demo (default: ST-001)")
    p_demo.add_argument("--subscribe-timeout", type=float, default=12.0, help="Live stream timeout (default: 12s)")

    sub.add_parser("interactive", help="Interactive shell reusing a single gRPC channel")
    return parser


def dispatch_command(args: argparse.Namespace, client: FloodMonitorClient, target: str) -> None:
    cmd = args.command
    if cmd == "stations":
        client.list_stations(
            river=args.river,
            is_active=parse_bool_flag(args.active),
            warning_level=parse_warning_level(args.warning_level),
        )
    elif cmd == "station":
        client.get_station(args.station_id)
    elif cmd == "latest":
        client.get_latest(args.station_id)
    elif cmd == "history":
        client.list_measurements(
            station_id=args.station_id,
            from_ts=parse_iso_timestamp(args.from_time),
            to_ts=parse_iso_timestamp(args.to_time),
            limit=args.limit,
            warning_level=parse_warning_level(args.warning_level),
        )
    elif cmd == "alerts":
        client.list_alerts(
            river=args.river,
            warning_level=parse_warning_level(args.warning_level),
        )
    elif cmd == "subscribe":
        run_subscribe(
            target=target,
            station_id=args.station_id,
            warning_level=parse_warning_level(args.warning_level),
            timeout_seconds=args.timeout,
            max_events=args.max_events,
        )
    elif cmd == "demo":
        print("=== 1. ListStations (all) ===")
        client.list_stations()
        print(f"\n=== 2. GetStation ({args.station}) ===")
        client.get_station(args.station)
        print(f"\n=== 3. GetLatestMeasurement ({args.station}) ===")
        client.get_latest(args.station)
        print(f"\n=== 4. ListMeasurements ({args.station}, limit=5) ===")
        client.list_measurements(args.station, limit=5)
        print("\n=== 5. ListAlerts ===")
        client.list_alerts()
        print(f"\n=== 6. SubscribeMeasurements ({args.station}, async stub) ===")
        run_subscribe(target=target, station_id=args.station, timeout_seconds=args.subscribe_timeout, max_events=2)


def run_interactive(parser: argparse.ArgumentParser, client: FloodMonitorClient, target: str) -> None:
    print(f"Connected to FloodMonitorService at {target} (reusing single gRPC channel).")
    print("Commands: stations | station <id> | latest <id> | history <id> [--limit N] | alerts | subscribe <id> [--timeout S] | exit")
    while True:
        try:
            line = input("floodmonitor> ").strip()
        except (EOFError, KeyboardInterrupt):
            print("\nExiting interactive client.")
            break
        if not line:
            continue
        if line.lower() in ("exit", "quit", "q"):
            break
        try:
            sub_args = parser.parse_args(shlex.split(line))
            if not sub_args.command or sub_args.command == "interactive":
                continue
            dispatch_command(sub_args, client, target)
        except SystemExit:
            # argparse prints usage on invalid arguments; stay in REPL
            continue
        except ValueError as err:
            print(f"Input error: {err}", file=sys.stderr)
        except grpc.RpcError as err:
            print_grpc_error(err)


def main(argv: Optional[list[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    target = f"{args.host}:{args.port}"

    with FloodMonitorClient(target=target, deadline_seconds=args.deadline) as client:
        if not args.command or args.command == "interactive":
            run_interactive(parser, client, target)
            return 0
        try:
            dispatch_command(args, client, target)
            return 0
        except ValueError as err:
            print(f"Input error: {err}", file=sys.stderr)
            return 2
        except grpc.RpcError as err:
            print_grpc_error(err)
            return 1


if __name__ == "__main__":
    raise SystemExit(main())
