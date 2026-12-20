#!/usr/bin/env python3
"""A stand-in provider for the proofs: speaks Gemini, OpenAI and Anthropic SSE, asks for one
tool call on the first turn and answers once it sees the tool result."""
import json, os, sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

GEMINI_CALL = {"candidates": [{"content": {"parts": [{"functionCall": {"name": "write_file", "args": {"path": "proof.txt", "content": "hello from the loop"}}}]}}]}
GEMINI_ANSWER = {"candidates": [{"content": {"parts": [{"text": "done"}]}}]}
OPENAI_CALL = {"choices": [{"delta": {"tool_calls": [{"index": 0, "id": "call_1", "function": {"name": "write_file", "arguments": json.dumps({"path": "proof.txt", "content": "hello from the loop"})}}]}}]}
OPENAI_ANSWER = {"choices": [{"delta": {"content": "done"}}]}
ANTHROPIC_CALL = {"type": "content_block_start", "index": 0, "content_block": {"type": "tool_use", "id": "toolu_1", "name": "write_file"}}
ANTHROPIC_ARGS = {"type": "content_block_delta", "index": 0, "delta": {"type": "input_json_delta", "partial_json": json.dumps({"path": "proof.txt", "content": "hello from the loop"})}}
ANTHROPIC_ANSWER = {"type": "content_block_delta", "index": 0, "delta": {"type": "text_delta", "text": "done"}}

class Handler(BaseHTTPRequestHandler):
    # A model file for the download proof: served from the path given on the command line.
    fixture = sys.argv[2] if len(sys.argv) > 2 else ""

    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass

    def do_GET(self):
        path = Handler.fixture
        if not path or not os.path.isfile(path):
            self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        body = open(path, "rb").read()
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Connection", "close")
        self.close_connection = True
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        body = self.rfile.read(length).decode("utf-8", "replace")
        second = "hello from the loop" in body and ("functionResponse" in body or '"role":"tool"' in body or "tool_result" in body)
        # The automation proof asks for a plain answer, so it exercises the queue rather than tools.
        plain = "say the proof word" in body
        if plain:
            chunks = [{"choices": [{"delta": {"content": "proof word"}}]},
                      {"choices": [{"delta": {"content": ""}, "finish_reason": "stop"}]}] if self.path.startswith("/openai") \
                else ([GEMINI_ANSWER] if self.path.startswith("/gemini") else [ANTHROPIC_ANSWER])
        elif self.path.startswith("/gemini"):
            chunks = [GEMINI_ANSWER] if second else [GEMINI_CALL]
        elif self.path.startswith("/anthropic"):
            chunks = [ANTHROPIC_ANSWER] if second else [ANTHROPIC_CALL, ANTHROPIC_ARGS]
        else:
            chunks = [OPENAI_ANSWER] if second else [OPENAI_CALL]
        payload = "".join("data: " + json.dumps(c) + "\n\n" for c in chunks).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Content-Length", str(len(payload)))
        # One request per connection: a kept-alive connection would hold a handler open and
        # the next caller (a background worker) would wait for it.
        self.send_header("Connection", "close")
        self.close_connection = True
        self.end_headers()
        self.wfile.write(payload)

if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
    ThreadingHTTPServer(("0.0.0.0", port), Handler).serve_forever()
