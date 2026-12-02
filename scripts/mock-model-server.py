#!/usr/bin/env python3
"""A stand-in for an OpenAI-compatible chat-completions endpoint.

Answers every POST /v1/chat/completions with a title of a known shape and
records a summary of each request, which GET /__requests returns. It exists so
the packaged application can be checked end to end without calling, or paying
for, a real model. The answer deliberately carries formatting the application
has to clean up (a label, Markdown emphasis, a closing period).

Usage: mock-model-server.py [port]
"""

import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

REPLIES = (
    ("你是对话标题归纳助手", "标题：**模拟模型返回的标题**。"),
    ("You write titles for conversations", "Title: **Returned by the mock model**."),
)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404, "unexpected path")
            return
        length = int(self.headers.get("Content-Length") or 0)
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except ValueError:
            self.send_error(400, "request body is not JSON")
            return

        messages = body.get("messages") or []
        system = next((m.get("content", "") for m in messages if m.get("role") == "system"), "")
        reply = next((text for marker, text in REPLIES if system.startswith(marker)), None)
        if reply is None:
            self.send_error(400, "system prompt is not one this stand-in knows")
            return

        self.server.requests.append({
            "path": self.path,
            "model": body.get("model"),
            "temperature": body.get("temperature"),
            "thinking": body.get("thinking"),
            "tools": body.get("tools"),
            "roles": [m.get("role") for m in messages],
            "system_prompt_starts_with": system[:24],
            "user_message_starts_with": next((m.get("content", "")[:40] for m in messages if m.get("role") == "user"), ""),
            "content_length_declared": "Content-Length" in self.headers,
            "chunked": "chunked" in (self.headers.get("Transfer-Encoding") or "").lower(),
        })

        payload = json.dumps({
            "id": "mock-1",
            "object": "chat.completion",
            "created": 0,
            "model": body.get("model"),
            "choices": [{"index": 0, "message": {"role": "assistant", "content": reply}, "finish_reason": "stop"}],
            "usage": {"prompt_tokens": 1, "completion_tokens": 1, "total_tokens": 2},
        }, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self):
        if self.path != "/__requests":
            self.send_error(404, "unexpected path")
            return
        payload = json.dumps(self.server.requests, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, format, *args):
        # Keep stdout clean; the smoke test reads /__requests instead.
        pass


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18089
    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    server.requests = []
    print("mock model listening on 127.0.0.1:%d" % port, flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
