from __future__ import annotations

import json
import threading
import time
from collections import defaultdict, deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

from persona_service import (
    MAX_REQUEST_BYTES,
    PersonaRejected,
    PersonaService,
    PersonaUnavailable,
    service_from_environment,
    validate_request,
)


class RequestLimiter:
    def __init__(self, limit: int = 60, window_seconds: int = 60) -> None:
        self.limit = limit
        self.window_seconds = window_seconds
        self.events: dict[str, deque[float]] = defaultdict(deque)
        self.lock = threading.Lock()

    def allow(self, address: str) -> bool:
        now = time.monotonic()
        with self.lock:
            events = self.events[address]
            while events and events[0] <= now - self.window_seconds:
                events.popleft()
            if len(events) >= self.limit:
                return False
            events.append(now)
            return True


class PersonaHandler(BaseHTTPRequestHandler):
    service: PersonaService
    limiter = RequestLimiter()

    def log_message(self, format: str, *args: object) -> None:
        # Request paths are fixed, but avoid future accidental body or identity logs.
        return

    def send_json(self, status: HTTPStatus, value: dict[str, object]) -> None:
        body = json.dumps(
            value, ensure_ascii=False, separators=(",", ":")
        ).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        if self.path == "/healthz":
            self.send_json(HTTPStatus.OK, {"ok": True})
            return
        self.send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

    def do_POST(self) -> None:
        if self.path != "/v1/iris/decorate":
            self.send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})
            return
        if not self.limiter.allow(self.client_address[0]):
            self.send_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": "rate_limited"})
            return
        length = self.headers.get("Content-Length")
        if length is None:
            self.send_json(HTTPStatus.LENGTH_REQUIRED, {"error": "invalid_request"})
            return
        try:
            size = int(length)
        except ValueError:
            self.send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_request"})
            return
        if size <= 0 or size > MAX_REQUEST_BYTES:
            self.send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "invalid_request"})
            return
        if self.headers.get_content_type() != "application/json":
            self.send_json(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, {"error": "invalid_request"})
            return
        raw = self.rfile.read(size)
        try:
            payload = json.loads(raw)
            scene, locale = validate_request(payload)
            reply = self.service.decorate(scene, locale)
        except (PersonaRejected, TypeError, UnicodeError, ValueError):
            self.send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_request"})
            return
        except PersonaUnavailable:
            self.send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "unavailable"})
            return
        self.send_json(
            HTTPStatus.OK,
            {"version": 1, "prefix": reply.prefix},
        )


def main() -> None:
    service, host, port = service_from_environment()
    PersonaHandler.service = service
    server = ThreadingHTTPServer((host, port), PersonaHandler)
    server.daemon_threads = True
    print(
        "iris persona service listening on "
        + host
        + ":"
        + str(port)
        + " soul-sha256="
        + service.soul_sha256
    )
    server.serve_forever()


if __name__ == "__main__":
    main()
