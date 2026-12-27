#!/usr/bin/env python3
"""Verify tool-level HITL convergence through Higress 2.2.8 ext-auth 2.0.5.

Run inside the higress-verify container. The ext-auth match_list matches POST
/mcp-servers/order-service without `x-approval-token` and forwards the request
body to hitl-approval-service.py, which parses the JSON-RPC `params.name` tool
name and only blocks high-risk `cancel_order`.
"""

import http.client
import json
import threading
import time
import urllib.request

GATEWAY = "127.0.0.1:8080"
APPROVAL_MODE_URL = "http://127.0.0.1:18083/admin/mode?mode=token"
BASE_HEADERS = {"x-api-key": "demo-secret-key", "Content-Type": "application/json"}
APPROVAL_TOKEN = "demo-approved-token"


def open_session():
    """Open a real MCP SSE stream and wait for the sessionId event."""
    session_id = [""]
    ready = threading.Event()

    def listen():
        request = urllib.request.Request(
            "http://" + GATEWAY + "/mcp-servers/order-service/sse",
            headers={"Accept": "text/event-stream", "x-api-key": "demo-secret-key"},
        )
        with urllib.request.urlopen(request, timeout=10) as response:
            for raw in response:
                line = raw.decode().strip()
                if line.startswith("data: ") and "sessionId" in line:
                    session_id[0] = line.split("sessionId=")[-1]
                    ready.set()
                    return

    threading.Thread(target=listen, daemon=True).start()
    assert ready.wait(8), "MCP SSE sessionId not received"
    time.sleep(0.2)
    return session_id[0]


def rpc(session_id, payload, extra_headers=None):
    """Send one JSON-RPC POST and return (status, response body prefix)."""
    connection = http.client.HTTPConnection(GATEWAY, timeout=8)
    headers = dict(BASE_HEADERS)
    headers.update(extra_headers or {})
    connection.request(
        "POST",
        "/mcp-servers/order-service?sessionId=" + session_id,
        body=json.dumps(payload),
        headers=headers,
    )
    response = connection.getresponse()
    status = response.status
    body = response.read().decode("utf-8", "replace")
    connection.close()
    return status, body[:160]


def main():
    """Assert low-risk calls pass without a token and cancel_order requires a token."""
    urllib.request.urlopen(APPROVAL_MODE_URL, timeout=5).read()
    session_id = open_session()
    rpc(session_id, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
    rpc(session_id, {"jsonrpc": "2.0", "method": "notifications/initialized"})

    tools_status, _ = rpc(session_id, {"jsonrpc": "2.0", "id": 2, "method": "tools/list", "params": {}})
    query_status, query_body = rpc(
        session_id,
        {
            "jsonrpc": "2.0",
            "id": 3,
            "method": "tools/call",
            "params": {"name": "query_order", "arguments": {"orderId": "1001"}},
        },
    )
    cancel_payload = {
        "jsonrpc": "2.0",
        "id": 4,
        "method": "tools/call",
        "params": {
            "name": "cancel_order",
            "arguments": {"orderId": "1002", "reason": "governance-verify"},
        },
    }
    cancel_denied_status, cancel_denied_body = rpc(session_id, cancel_payload)
    cancel_allowed_status, _ = rpc(
        session_id, cancel_payload, {"x-approval-token": APPROVAL_TOKEN}
    )

    print("tools/list", tools_status)
    print("query_order", query_status, query_body[:80])
    print("cancel_order no token", cancel_denied_status, cancel_denied_body)
    print("cancel_order with token", cancel_allowed_status)
    ok = (
        tools_status == 200
        and query_status == 200
        and "PAID" in query_body
        and cancel_denied_status == 403
        and '"allowed": false' in cancel_denied_body
        and cancel_allowed_status == 200
    )
    print("HITL_TOOL_CONVERGENCE_OK" if ok else "HITL_TOOL_CONVERGENCE_FAIL")


if __name__ == "__main__":
    main()
