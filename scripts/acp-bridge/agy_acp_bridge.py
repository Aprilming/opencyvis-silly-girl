#!/usr/bin/env python3
"""
Lightweight WebSocket-to-stdio bridge for official `agy acp`.

Strict single-process design (ideal for 1 GB RAM VPS):
- Never spawns more than ONE `agy acp` subprocess at any time.
- Reuses the single persistent `agy acp` process across WebSocket reconnects:
  caches the first `initialize` response so reconnecting clients skip
  re-initializing the already-initialized subprocess and jump straight to
  `session/new` in milliseconds.
- 16 MiB stdout/stderr line buffer limit (avoids asyncio's 64 KiB cap).
- Bearer token authentication (`ACP_BRIDGE_TOKEN` or `--token`).

Requirements:
    pip install websockets
"""

import argparse
import asyncio
import hmac
import json
import logging
import os
import shlex
import signal
import sys
import time
from pathlib import Path
from typing import Optional

try:
    import websockets
    from websockets.http11 import Response
    from websockets.datastructures import Headers
except ImportError:
    print("Missing dependency: pip install websockets", file=sys.stderr)
    sys.exit(1)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s [acp-bridge] %(message)s",
)
log = logging.getLogger("acp-bridge")

STREAM_LIMIT_BYTES = 16 * 1024 * 1024


def parse_json_line(raw_line: str) -> Optional[dict]:
    try:
        obj = json.loads(raw_line)
        return obj if isinstance(obj, dict) else None
    except Exception:
        return None


def rewrite_session_cwd(obj: dict, default_cwd: str) -> str:
    if obj.get("method") == "session/new":
        params = obj.get("params")
        if isinstance(params, dict):
            cwd = str(params.get("cwd", "")).strip()
            if not cwd or cwd == ".":
                params["cwd"] = default_cwd
    return json.dumps(obj, ensure_ascii=False)


class SingleAcpBridge:
    """Owns at most ONE persistent `agy acp` subprocess and routes one active WS client."""

    def __init__(
        self,
        command: list[str],
        default_cwd: str,
        token: Optional[str],
        ws_path: str,
    ) -> None:
        self.command = command
        self.default_cwd = os.path.abspath(os.path.expanduser(default_cwd))
        self.token = token
        self.ws_path = ws_path

        self._proc: Optional[asyncio.subprocess.Process] = None
        self._proc_lock = asyncio.Lock()
        self._stdout_task: Optional[asyncio.Task] = None
        self._stderr_task: Optional[asyncio.Task] = None

        self._active_ws = None
        self._cached_init_result: Optional[dict] = None
        self._pending_methods: dict[int, tuple[str, float]] = {}

    def process_request(self, connection, request):
        path = request.path.split("?", 1)[0]
        if path == "/health":
            return Response(200, "OK", Headers([("Content-Type", "text/plain")]), b"ok\n")
        if path != self.ws_path:
            return Response(404, "Not Found", Headers(), b"Not Found\n")
        if self.token:
            auth = request.headers.get("Authorization", "")
            expected = f"Bearer {self.token}"
            if not hmac.compare_digest(auth, expected):
                log.warning("Rejected unauthorized connection from %s", connection.remote_address)
                return Response(401, "Unauthorized", Headers(), b"Unauthorized\n")
        return None

    async def ensure_process(self) -> asyncio.subprocess.Process:
        async with self._proc_lock:
            if self._proc is not None and self._proc.returncode is None:
                return self._proc

            self._cached_init_result = None
            self._pending_methods.clear()
            os.makedirs(self.default_cwd, exist_ok=True)

            t0 = time.monotonic()
            proc = await asyncio.create_subprocess_exec(
                *self.command,
                stdin=asyncio.subprocess.PIPE,
                stdout=asyncio.subprocess.PIPE,
                stderr=asyncio.subprocess.PIPE,
                cwd=self.default_cwd,
                limit=STREAM_LIMIT_BYTES,
            )
            self._proc = proc
            log.info(
                "Started single agy process pid=%s in %.0fms",
                proc.pid,
                (time.monotonic() - t0) * 1000,
            )
            self._stdout_task = asyncio.create_task(self._pump_stdout(proc), name="agy_stdout")
            self._stderr_task = asyncio.create_task(self._pump_stderr(proc), name="agy_stderr")
            return proc

    async def _pump_stdout(self, proc: asyncio.subprocess.Process) -> None:
        assert proc.stdout is not None
        try:
            while True:
                line = await proc.stdout.readline()
                if not line:
                    break
                text = line.decode("utf-8", errors="replace").strip()
                if not text:
                    continue

                obj = parse_json_line(text)
                if obj is not None and "id" in obj and "method" not in obj:
                    req_id = obj.get("id")
                    if isinstance(req_id, int) and req_id in self._pending_methods:
                        method_name, started = self._pending_methods.pop(req_id)
                        elapsed = (time.monotonic() - started) * 1000
                        log.info("[timing pid=%s] %s completed in %.0fms", proc.pid, method_name, elapsed)
                        if method_name == "initialize" and "result" in obj and isinstance(obj["result"], dict):
                            self._cached_init_result = obj["result"]

                ws = self._active_ws
                if ws is not None:
                    try:
                        await ws.send(text)
                    except Exception as exc:
                        log.debug("Failed to forward stdout to WS: %s", exc)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            log.warning("agy stdout pump error (pid=%s): %s", proc.pid, exc)
        finally:
            log.warning("agy process pid=%s stdout closed (rc=%s)", proc.pid, proc.returncode)
            self._cached_init_result = None

    async def _pump_stderr(self, proc: asyncio.subprocess.Process) -> None:
        assert proc.stderr is not None
        try:
            while True:
                line = await proc.stderr.readline()
                if not line:
                    break
                log.info("[agy stderr pid=%s] %s", proc.pid, line.decode("utf-8", errors="replace").rstrip())
        except asyncio.CancelledError:
            raise
        except Exception:
            pass

    async def handle_client(self, websocket) -> None:
        remote = websocket.remote_address
        # Atomically claim active_ws BEFORE awaiting prev_ws.close so concurrent connects cannot race
        prev_ws = self._active_ws
        self._active_ws = websocket
        if prev_ws is not None and prev_ws is not websocket:
            log.info("Replacing previous client with new connection from %s", remote)
            try:
                await prev_ws.close(1000, "replaced by newer client")
            except Exception:
                pass
        proc = await self.ensure_process()
        reused = self._cached_init_result is not None
        log.info("Client connected: %s -> pid=%s (reused_init=%s)", remote, proc.pid, reused)

        try:
            async for message in websocket:
                if isinstance(message, bytes):
                    message = message.decode("utf-8", errors="replace")
                for raw_line in message.splitlines():
                    line = raw_line.strip()
                    if not line:
                        continue
                    obj = parse_json_line(line)
                    if obj is not None:
                        method = obj.get("method")
                        req_id = obj.get("id")

                        # Reuse cached initialize result on the persistent process
                        if method == "initialize" and self._cached_init_result is not None and req_id is not None:
                            reply = json.dumps(
                                {"jsonrpc": "2.0", "id": req_id, "result": self._cached_init_result},
                                ensure_ascii=False,
                            )
                            log.info("[timing pid=%s] initialize served from cache (0ms)", proc.pid)
                            await websocket.send(reply)
                            continue

                        line = rewrite_session_cwd(obj, self.default_cwd)
                        if isinstance(method, str) and method in ("initialize", "session/new", "session/prompt"):
                            if isinstance(req_id, int):
                                self._pending_methods[req_id] = (method, time.monotonic())

                    proc = await self.ensure_process()
                    assert proc.stdin is not None
                    proc.stdin.write((line + "\n").encode("utf-8"))
                    await proc.stdin.drain()
        except websockets.ConnectionClosed:
            pass
        except Exception as exc:
            log.warning("Client loop error (%s): %s", remote, exc)
        finally:
            if self._active_ws is websocket:
                self._active_ws = None
            # Keep the single agy process alive for instant reuse on next connect
            log.info("Client disconnected: %s (keeping single agy pid=%s alive)", remote, proc.pid)

    async def shutdown(self) -> None:
        if self._stdout_task:
            self._stdout_task.cancel()
        if self._stderr_task:
            self._stderr_task.cancel()
        proc = self._proc
        self._proc = None
        if proc is not None and proc.returncode is None:
            proc.terminate()
            try:
                await asyncio.wait_for(proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                proc.kill()
                await proc.wait()


async def run_server(args: argparse.Namespace) -> None:
    token = args.token or os.environ.get("ACP_BRIDGE_TOKEN", "").strip()
    if not token and not args.allow_unauthenticated:
        log.error(
            "Refusing to start without a Bearer token. Set ACP_BRIDGE_TOKEN or pass --token "
            "(or --allow-unauthenticated for localhost-only testing)."
        )
        sys.exit(2)

    cmd = shlex.split(args.cmd)
    bridge = SingleAcpBridge(
        command=cmd,
        default_cwd=args.cwd,
        token=token or None,
        ws_path=args.path,
    )

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        loop.add_signal_handler(sig, stop_event.set)

    log.info(
        "Listening on ws://%s:%d%s (cmd=%s, cwd=%s, auth=%s, mode=single-persistent)",
        args.host,
        args.port,
        args.path,
        args.cmd,
        bridge.default_cwd,
        "Bearer" if token else "DISABLED",
    )

    # Pre-start the ONE persistent agy process once on boot
    await bridge.ensure_process()

    try:
        async with websockets.serve(
            bridge.handle_client,
            args.host,
            args.port,
            process_request=bridge.process_request,
            max_size=16 * 1024 * 1024,
            ping_interval=25,
            ping_timeout=20,
        ):
            await stop_event.wait()
    finally:
        await bridge.shutdown()


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Single-process WebSocket-to-stdio bridge for `agy acp`")
    p.add_argument("--host", default="127.0.0.1", help="Bind host (default: 127.0.0.1)")
    p.add_argument("--port", type=int, default=8765, help="Bind port (default: 8765)")
    p.add_argument("--path", default="/acp", help="WebSocket endpoint path (default: /acp)")
    p.add_argument("--cmd", default="agy acp", help="ACP subprocess command (default: 'agy acp')")
    p.add_argument("--cwd", default=str(Path.home() / "workspace"), help="Default working directory for sessions")
    p.add_argument("--token", default="", help="Bearer auth token (or set ACP_BRIDGE_TOKEN)")
    p.add_argument("--allow-unauthenticated", action="store_true", help="Allow connections without Bearer token")
    return p.parse_args()


if __name__ == "__main__":
    asyncio.run(run_server(parse_args()))
