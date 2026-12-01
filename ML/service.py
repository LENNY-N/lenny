"""Private HTTP transport for the packaged categorizer."""

import json
import sys
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.request import urlopen
from uuid import UUID

PORT = 8090
MAX_BODY_BYTES = 64 * 1024


class Worker(HTTPServer):
    request_queue_size = 8

    def __init__(self, suggester):
        self.suggester = suggester
        super().__init__(("0.0.0.0", PORT), Handler)

    def get_request(self):
        connection, address = super().get_request()
        connection.settimeout(1)
        return connection, address


class Handler(BaseHTTPRequestHandler):
    def reply(self, status, payload):
        body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/health":
            self.reply(200, {"status": "UP"})
        else:
            self.reply(404, {"status": "not_found"})

    def do_POST(self):
        if self.path != "/suggest":
            self.reply(404, {"status": "not_found"})
            return
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= MAX_BODY_BYTES:
                raise ValueError
            request = json.loads(self.rfile.read(length).decode("utf-8"))
            description = request["description"]
            active = request["activeCategoryIds"]
            if not isinstance(description, str) or not 10 <= len(description.strip()) <= 4000:
                raise ValueError
            if not isinstance(active, list) or len(active) > 256:
                raise ValueError
            allowed = {str(UUID(value)) for value in active if isinstance(value, str)}
            if len(allowed) != len(active):
                raise ValueError
        except (ValueError, KeyError, TypeError, TimeoutError):
            self.reply(400, {"status": "invalid_request"})
            return
        try:
            result = self.server.suggester.suggest(description, allowed)
        except Exception as error:
            # Log the exception type without emitting customer text.
            print(f"category inference failed: {type(error).__name__}", file=sys.stderr)
            self.reply(503, {"status": "no_suggestion", "reason": "model_unavailable"})
            return
        self.reply(200, result)

    def log_message(self, format, *args):
        pass


def main():
    if sys.argv[1:] == ["health"]:
        with urlopen(f"http://127.0.0.1:{PORT}/health", timeout=2) as response:
            if json.load(response) != {"status": "UP"}:
                raise SystemExit(1)
    else:
        from category_model import CategorySuggester

        suggester = CategorySuggester()
        result = suggester.suggest("Water is dripping from the pipe under my kitchen sink")
        if result.get("categoryId") != "10000000-0000-4000-8000-000000000001":
            raise RuntimeError("Packaged category model failed its startup check")
        with Worker(suggester) as worker:
            worker.serve_forever()


if __name__ == "__main__":
    main()
