#!/usr/bin/env python3
"""Reproducible five-dimension rate-limit load test for live Higress 2.2.8.

Run inside the higress-verify container (Python 3.10 standard library only).
Assumes the order-service MCP bridge and `mcp-cluster-five-dim-rate-limit.internal`
(cluster-key-rate-limit 2.0.5) are installed, and the approval callback is in
`allow` mode so HITL does not mask rate-limit decisions.

Each case fires 8 concurrent JSON-RPC `tools/list` POSTs on a real MCP SSE
session with 4 workers. Per-dimension threshold is 2 QPS; cases are paced
1.1 s apart so Redis token buckets refill between dimensions.
"""

import collections
import http.client
import json
import ssl
import threading
import time
import urllib.request

GATEWAY = "127.0.0.1:8080"
API_SERVER = "https://127.0.0.1:18443"
PLUGIN_PATH = (
    "/apis/extensions.higress.io/v1alpha1/namespaces/higress-system/"
    "wasmplugins/mcp-cluster-five-dim-rate-limit.internal"
)
APPROVAL_MODE_URL = "http://127.0.0.1:18083/admin/mode?mode=allow"
BASE_HEADERS = {"x-api-key": "demo-secret-key", "Content-Type": "application/json"}
CONCURRENCY = 4
BURST_SIZE = 8
PACE_SECONDS = 1.1

# (label, extra headers, expected to be throttled)
CASES = [
    ("tenant-t100", {"x-tenant-id": "tenant-t100"}, True),
    ("tenant-t200", {"x-tenant-id": "tenant-t200"}, False),
    ("agent-alpha", {"x-agent-id": "agent-alpha"}, True),
    ("agent-beta", {"x-agent-id": "agent-beta"}, False),
    ("user-u100", {"x-user-id": "user-u100"}, True),
    ("user-u200", {"x-user-id": "user-u200"}, False),
    ("cancel_order", {"x-tool-name": "cancel_order"}, True),
    ("query_order", {"x-tool-name": "query_order"}, False),
]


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
    """Send one JSON-RPC POST on the established MCP session."""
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
    response.read()
    connection.close()
    return status


def burst(session_id, extra_headers):
    """Fire BURST_SIZE concurrent requests through CONCURRENCY workers."""
    results = [None] * BURST_SIZE
    lock = threading.Lock()
    index = [0]

    def worker():
        while True:
            with lock:
                if index[0] >= BURST_SIZE:
                    return
                slot = index[0]
                index[0] += 1
            results[slot] = rpc(
                session_id,
                {"jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {}},
                extra_headers,
            )

    threads = [threading.Thread(target=worker, daemon=True) for _ in range(CONCURRENCY)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(timeout=15)
    return dict(collections.Counter(results))


def main():
    """Run the five-dimension burst and assert every dimension behaves as configured."""
    urllib.request.urlopen(APPROVAL_MODE_URL, timeout=5).read()
    config = json.load(
        urllib.request.urlopen(
            API_SERVER + PLUGIN_PATH,
            context=ssl._create_unverified_context(),
            timeout=10,
        )
    )
    print("PLUGIN", config["metadata"]["name"], "rules=", len(config["spec"]["defaultConfig"]["rule_items"]))
    session_id = open_session()
    rpc(session_id, {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}})
    time.sleep(2.0)

    passed = True
    for label, headers, throttled in CASES:
        outcome = burst(session_id, headers)
        expected = outcome.get(429, 0) > 0 if throttled else outcome.get(429, 0) == 0
        passed = passed and expected and outcome.get(503, 0) == 0
        print(label, outcome, "OK" if expected else "MISMATCH")
        time.sleep(PACE_SECONDS)
    print("FIVE_DIM_RATE_LIMIT_OK" if passed else "FIVE_DIM_RATE_LIMIT_FAIL")


if __name__ == "__main__":
    main()
