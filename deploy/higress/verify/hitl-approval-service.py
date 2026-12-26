"""HITL approval callback service used by the Higress ext-auth WasmPlugin live verification.

The service receives `forward_auth` requests from Higress before a high-risk MCP tool call
reaches the upstream order service. A pending human approval is represented by the
`x-approval-token` request header: without a valid token the callback returns HTTP 403,
so the gateway rejects the `cancel_order` invocation; with the approved token it returns
HTTP 200 and the MCP call proceeds. An admin mode switch makes the deny/allow path
deterministic for load tests.
"""

import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = "0.0.0.0"
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 18083
APPROVAL_TOKEN = "demo-approved-token"
HIGH_RISK_PATH_MARKER = "/cancel"
HIGH_RISK_TOOL_MARKER = "cancel_order"
APPROVAL_HEADER = "X-Approval-Token"
REASON_HEADER = "X-HITL-Reason"
TOOL_HEADER = "X-Mcp-Tool"
STATE_FILE = "/tmp/hitl-approval-mode.json"

MODE_DENY = "deny"
MODE_TOKEN = "token"
MODE_ALLOW = "allow"


def read_mode():
    """Read the current approval decision mode from the shared state file."""
    try:
        with open(STATE_FILE, "r", encoding="utf-8") as state_file:
            return json.load(state_file).get("mode", MODE_TOKEN)
    except (OSError, ValueError):
        return MODE_TOKEN


def write_mode(mode):
    """Persist the approval decision mode so tests can switch it without restarting."""
    with open(STATE_FILE, "w", encoding="utf-8") as state_file:
        json.dump({"mode": mode}, state_file)


class ApprovalHandler(BaseHTTPRequestHandler):
    """HTTP handler implementing the HITL approval callback contract."""

    def _respond(self, status, body="", reason=""):
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        if reason:
            self.send_header(REASON_HEADER, reason)
        self.end_headers()
        self.wfile.write(body.encode("utf-8"))

    def do_GET(self):
        if self.path.startswith("/health"):
            self._respond(200, json.dumps({"status": "ok", "mode": read_mode()}))
            return
        if self.path.startswith("/admin/mode"):
            mode = self.path.split("mode=", 1)[1] if "mode=" in self.path else MODE_TOKEN
            if mode not in (MODE_ALLOW, MODE_DENY, MODE_TOKEN):
                self._respond(400, json.dumps({"error": "invalid mode"}))
                return
            write_mode(mode)
            self._respond(200, json.dumps({"mode": mode}))
            return
        self._respond(404, json.dumps({"error": "not found"}))

    def do_POST(self):
        if self.path.startswith("/admin/mode"):
            length = int(self.headers.get("Content-Length", "0"))
            payload = json.loads(self.rfile.read(length) or b"{}")
            mode = payload.get("mode", MODE_TOKEN)
            if mode not in (MODE_ALLOW, MODE_DENY, MODE_TOKEN):
                self._respond(400, json.dumps({"error": "invalid mode"}))
                return
            write_mode(mode)
            self._respond(200, json.dumps({"mode": mode}))
            return
        if not self.path.startswith("/api/v1/approvals/check"):
            self._respond(404, json.dumps({"error": "not found"}))
            return

        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length).decode("utf-8", "replace") if length else ""
        forwarded_uri = self.headers.get("X-Forwarded-Uri", "")
        mode = read_mode()
        token = self.headers.get(APPROVAL_HEADER, "")
        tool_name = self.headers.get(TOOL_HEADER, "")
        high_risk = (
            HIGH_RISK_PATH_MARKER in forwarded_uri
            or HIGH_RISK_TOOL_MARKER in body
            or HIGH_RISK_TOOL_MARKER in forwarded_uri
            or tool_name == HIGH_RISK_TOOL_MARKER
        )

        print(
            json.dumps(
                {
                    "event": "approval_check",
                    "path": forwarded_uri,
                    "method": self.headers.get("X-Forwarded-Method", ""),
                    "tool": tool_name,
                    "mode": mode,
                    "high_risk": high_risk,
                    "token_present": bool(token),
                    "body": body[:200],
                }
            ),
            flush=True,
        )

        if not high_risk or mode == MODE_ALLOW or (mode == MODE_TOKEN and token == APPROVAL_TOKEN):
            self._respond(200, json.dumps({"allowed": True, "decision": "allow"}))
            return

        reason = "approval_denied" if mode == MODE_DENY else "approval_required"
        self._respond(403, json.dumps({"allowed": False, "decision": "deny"}), reason)

    def log_message(self, fmt, *args):
        return


if __name__ == "__main__":
    write_mode(MODE_TOKEN)
    print(f"approval service listening on {HOST}:{PORT}", flush=True)
    ThreadingHTTPServer((HOST, PORT), ApprovalHandler).serve_forever()
