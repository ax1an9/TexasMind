"""Lightweight async STOMP 1.2 client over WebSocket for TexasMind benchmarking."""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
import json
from typing import Any, Awaitable, Callable
from urllib.parse import urlparse

import websockets
from websockets.asyncio.client import ClientConnection

NULL_OCTET = "\x00"


class StompError(RuntimeError):
    """Raised when the STOMP broker returns an ERROR frame or protocol error occurs."""


@dataclass(slots=True)
class StompFrame:
    """A single STOMP 1.2 protocol frame."""

    command: str
    headers: dict[str, str] = field(default_factory=dict)
    body: str = ""

    def json(self) -> Any:
        """Parse the frame body as JSON."""
        return json.loads(self.body) if self.body else None


def escape_header_value(value: str) -> str:
    """Escape a STOMP 1.2 header key or value per the STOMP 1.2 specification."""
    return (
        value.replace("\\", "\\\\")
        .replace("\r", "\\r")
        .replace("\n", "\\n")
        .replace(":", "\\c")
    )


def unescape_header_value(value: str) -> str:
    """Unescape a STOMP 1.2 header key or value per the STOMP 1.2 specification."""
    out: list[str] = []
    i = 0
    n = len(value)
    while i < n:
        ch = value[i]
        if ch == "\\" and i + 1 < n:
            nxt = value[i + 1]
            if nxt == "r":
                out.append("\r")
            elif nxt == "n":
                out.append("\n")
            elif nxt == "c":
                out.append(":")
            elif nxt == "\\":
                out.append("\\")
            else:
                out.append("\\" + nxt)
            i += 2
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def encode_frame(frame: StompFrame) -> str:
    """Serialize a StompFrame into a STOMP 1.2 wire-format string."""
    lines = [frame.command]
    # CONNECT and CONNECTED headers are not escaped per STOMP 1.2 spec.
    should_escape = frame.command not in ("CONNECT", "CONNECTED")
    for key, val in frame.headers.items():
        if should_escape:
            lines.append(f"{escape_header_value(key)}:{escape_header_value(str(val))}")
        else:
            lines.append(f"{key}:{val}")
    return "\n".join(lines) + "\n\n" + frame.body + NULL_OCTET


def encode_heartbeat() -> str:
    """Return a STOMP heartbeat frame (single LF)."""
    return "\n"


def decode_frame(raw: str | bytes) -> StompFrame | None:
    """Parse a raw STOMP 1.2 frame string/bytes.

    Returns ``None`` for heartbeat frames (only LF/CRLF).
    """
    text = raw.decode("utf-8") if isinstance(raw, bytes) else raw

    # Strip leading empty lines (heartbeats) before a command or pure heartbeat.
    stripped = text.lstrip("\r\n")
    if not stripped:
        return None

    # Locate header/body separator (supports both \r\n\r\n and \n\n).
    sep_idx = stripped.find("\n\n")
    sep_len = 2
    crlf_idx = stripped.find("\r\n\r\n")
    if crlf_idx != -1 and (sep_idx == -1 or crlf_idx < sep_idx):
        sep_idx = crlf_idx
        sep_len = 4

    if sep_idx == -1:
        raise StompError(f"Malformed STOMP frame (missing header terminator): {stripped[:80]!r}")

    header_block = stripped[:sep_idx]
    body_part = stripped[sep_idx + sep_len :]

    header_lines = header_block.replace("\r\n", "\n").split("\n")
    command = header_lines[0].strip()
    if not command:
        return None

    should_unescape = command not in ("CONNECT", "CONNECTED")
    headers: dict[str, str] = {}
    for line in header_lines[1:]:
        if not line:
            continue
        colon_idx = line.find(":")
        if colon_idx == -1:
            continue
        raw_key = line[:colon_idx]
        raw_val = line[colon_idx + 1 :]
        if should_unescape:
            key = unescape_header_value(raw_key)
            val = unescape_header_value(raw_val)
        else:
            key = raw_key
            val = raw_val
        # Per STOMP 1.2 spec, the first entry for a repeated header wins.
        if key not in headers:
            headers[key] = val

    # Trim trailing NUL terminator and any trailing EOLs after NUL.
    nul_idx = body_part.find(NULL_OCTET)
    if nul_idx != -1:
        body = body_part[:nul_idx]
    else:
        body = body_part

    return StompFrame(command=command, headers=headers, body=body)


def build_ws_url(base_url: str, ws_path: str = "/ws/poker/websocket") -> str:
    """Convert an HTTP(S) base URL + WebSocket path into a WS(S) URL."""
    parsed = urlparse(base_url.strip())
    if parsed.scheme in ("http", "ws"):
        ws_scheme = "ws"
    elif parsed.scheme in ("https", "wss"):
        ws_scheme = "wss"
    else:
        raise ValueError(f"Unsupported URL scheme in base_url: {base_url!r}")

    netloc = parsed.netloc
    base_path = parsed.path.rstrip("/")
    clean_ws_path = "/" + ws_path.lstrip("/")
    return f"{ws_scheme}://{netloc}{base_path}{clean_ws_path}"


MessageCallback = Callable[[StompFrame], Awaitable[None] | None]


class AsyncStompClient:
    """Minimal async STOMP 1.2 client running over a raw WebSocket connection."""

    def __init__(
        self,
        ws_url: str,
        *,
        token: str | None = None,
        host: str | None = None,
        heartbeat_ms: tuple[int, int] = (10000, 10000),
        connect_timeout: float = 10.0,
    ) -> None:
        self.ws_url = ws_url
        self.token = token
        self.host = host or (urlparse(ws_url).hostname or "localhost")
        self.heartbeat_ms = heartbeat_ms
        self.connect_timeout = connect_timeout

        self._ws: ClientConnection | None = None
        self._recv_task: asyncio.Task[None] | None = None
        self._heartbeat_task: asyncio.Task[None] | None = None
        self._send_lock = asyncio.Lock()

        self._sub_counter = 0
        self._callbacks_by_sub: dict[str, MessageCallback] = {}
        self._callbacks_by_dest: dict[str, list[MessageCallback]] = {}
        self._connected_frame: StompFrame | None = None
        self._closed = False
        self._on_error: MessageCallback | None = None

    def set_error_handler(self, callback: MessageCallback) -> None:
        """Register an optional handler for STOMP ERROR frames received after connect."""
        self._on_error = callback

    async def __aenter__(self) -> AsyncStompClient:
        await self.connect()
        return self

    async def __aexit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        await self.disconnect()

    async def connect(self) -> StompFrame:
        """Open the WebSocket and perform the STOMP 1.2 CONNECT/CONNECTED handshake."""
        self._ws = await asyncio.wait_for(
            websockets.connect(
                self.ws_url,
                ping_interval=None,
                close_timeout=5.0,
                max_size=4 * 1024 * 1024,
            ),
            timeout=self.connect_timeout,
        )

        cx, cy = self.heartbeat_ms
        headers: dict[str, str] = {
            "accept-version": "1.2",
            "host": self.host,
            "heart-beat": f"{cx},{cy}",
        }
        if self.token:
            headers["token"] = self.token

        await self._send_raw(encode_frame(StompFrame("CONNECT", headers)))

        # Wait for CONNECTED frame (skip any heartbeats).
        deadline = asyncio.get_running_loop().time() + self.connect_timeout
        while True:
            remaining = deadline - asyncio.get_running_loop().time()
            if remaining <= 0:
                await self._close_ws()
                raise TimeoutError(f"Timed out waiting for STOMP CONNECTED from {self.ws_url}")
            raw = await asyncio.wait_for(self._ws.recv(), timeout=remaining)
            frame = decode_frame(raw)
            if frame is None:
                continue
            if frame.command == "CONNECTED":
                self._connected_frame = frame
                break
            if frame.command == "ERROR":
                await self._close_ws()
                msg = frame.headers.get("message", frame.body)
                raise StompError(f"STOMP CONNECT rejected: {msg}")
            # Ignore unexpected pre-connect frames.

        # Negotiate client->server heartbeat interval.
        server_hb = self._connected_frame.headers.get("heart-beat", "0,0")
        try:
            _, sy_str = server_hb.split(",", 1)
            sy = int(sy_str.strip())
        except ValueError:
            sy = 0

        send_hb_ms = max(cx, sy) if (cx > 0 and sy > 0) else 0

        self._closed = False
        self._recv_task = asyncio.create_task(self._recv_loop())
        if send_hb_ms > 0:
            self._heartbeat_task = asyncio.create_task(self._heartbeat_loop(send_hb_ms / 1000.0))

        return self._connected_frame

    async def subscribe(
        self,
        destination: str,
        callback: MessageCallback | None = None,
        *,
        sub_id: str | None = None,
        ack: str = "auto",
    ) -> str:
        """Subscribe to a STOMP destination and register an optional frame callback."""
        if sub_id is None:
            self._sub_counter += 1
            sub_id = f"sub-{self._sub_counter}"

        if callback is not None:
            self._callbacks_by_sub[sub_id] = callback
            self._callbacks_by_dest.setdefault(destination, []).append(callback)

        frame = StompFrame(
            "SUBSCRIBE",
            headers={
                "id": sub_id,
                "destination": destination,
                "ack": ack,
            },
        )
        await self._send_raw(encode_frame(frame))
        return sub_id

    async def unsubscribe(self, sub_id: str) -> None:
        """Unsubscribe an active subscription."""
        cb = self._callbacks_by_sub.pop(sub_id, None)
        if cb is not None:
            for cbs in self._callbacks_by_dest.values():
                if cb in cbs:
                    cbs.remove(cb)
        await self._send_raw(encode_frame(StompFrame("UNSUBSCRIBE", headers={"id": sub_id})))

    async def send(
        self,
        destination: str,
        body: str | dict[str, Any] = "",
        *,
        content_type: str = "application/json",
        headers: dict[str, str] | None = None,
    ) -> None:
        """Send a STOMP SEND frame to the specified destination."""
        payload = json.dumps(body, separators=(",", ":")) if isinstance(body, dict) else body
        frame_headers: dict[str, str] = {
            "destination": destination,
            "content-type": content_type,
            "content-length": str(len(payload.encode("utf-8"))),
        }
        if headers:
            frame_headers.update(headers)
        await self._send_raw(encode_frame(StompFrame("SEND", headers=frame_headers, body=payload)))

    async def send_heartbeat(self) -> None:
        """Send a single STOMP heartbeat frame."""
        await self._send_raw(encode_heartbeat())

    async def disconnect(self) -> None:
        """Send STOMP DISCONNECT and close the underlying WebSocket."""
        if self._closed:
            return
        self._closed = True

        if self._heartbeat_task is not None:
            self._heartbeat_task.cancel()
            try:
                await self._heartbeat_task
            except asyncio.CancelledError:
                pass
            self._heartbeat_task = None

        if self._ws is not None:
            try:
                await self._send_raw(encode_frame(StompFrame("DISCONNECT")))
            except Exception:
                pass

        if self._recv_task is not None:
            self._recv_task.cancel()
            try:
                await self._recv_task
            except asyncio.CancelledError:
                pass
            self._recv_task = None

        await self._close_ws()

    async def _send_raw(self, data: str) -> None:
        if self._ws is None:
            raise StompError("STOMP client is not connected")
        async with self._send_lock:
            await self._ws.send(data)

    async def _close_ws(self) -> None:
        if self._ws is not None:
            try:
                await self._ws.close()
            except Exception:
                pass
            self._ws = None

    async def _heartbeat_loop(self, interval_sec: float) -> None:
        while not self._closed:
            await asyncio.sleep(interval_sec)
            try:
                await self.send_heartbeat()
            except Exception:
                return

    async def _recv_loop(self) -> None:
        assert self._ws is not None
        try:
            async for raw in self._ws:
                frame = decode_frame(raw)
                if frame is None:
                    continue
                if frame.command == "MESSAGE":
                    await self._dispatch_message(frame)
                elif frame.command == "ERROR" and self._on_error is not None:
                    await self._invoke_callback(self._on_error, frame)
        except asyncio.CancelledError:
            raise
        except Exception:
            # Connection closed or errored; callers waiting on events will time out cleanly.
            return

    async def _dispatch_message(self, frame: StompFrame) -> None:
        sub_id = frame.headers.get("subscription")
        if sub_id and sub_id in self._callbacks_by_sub:
            await self._invoke_callback(self._callbacks_by_sub[sub_id], frame)
            return
        dest = frame.headers.get("destination")
        if dest and dest in self._callbacks_by_dest:
            for cb in list(self._callbacks_by_dest[dest]):
                await self._invoke_callback(cb, frame)

    @staticmethod
    async def _invoke_callback(cb: MessageCallback, frame: StompFrame) -> None:
        result = cb(frame)
        if asyncio.iscoroutine(result) or isinstance(result, Awaitable):
            await result
