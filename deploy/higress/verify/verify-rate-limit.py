#!/usr/bin/env python3
"""Load-test Higress key-rate-limit 3 QPS on a live MCP session.

The test establishes a real MCP SSE session first, then sends a burst of
`tools/list` JSON-RPC messages with the configured x-api-key and records
HTTP 200 vs HTTP 429 responses.
"""

import collections
import http.client
import json
import threading
import time
import urllib.request

GW = '127.0.0.1:8080'
API_KEY = 'demo-secret-key'
HEADERS = {'x-api-key': API_KEY, 'Content-Type': 'application/json'}
BODY = json.dumps({'jsonrpc': '2.0', 'id': 1, 'method': 'tools/list', 'params': {}}).encode()
REQUESTS = 12
WORKERS = 6


def open_session():
    sid = ''
    event = threading.Event()

    def listen():
        req = urllib.request.Request('http://' + GW + '/mcp-servers/order-service/sse',
                                     headers={'Accept': 'text/event-stream', 'x-api-key': API_KEY})
        with urllib.request.urlopen(req, timeout=15) as response:
            for raw in response:
                line = raw.decode().strip()
                if line.startswith('data: ') and 'sessionId' in line:
                    sid = line.split('sessionId=')[-1]
                    event.set()
                    return

    thread = threading.Thread(target=listen, daemon=True)
    thread.start()
    assert event.wait(10), 'no MCP session endpoint'
    time.sleep(0.2)
    return sid


def send_one(session, payload):
    conn = http.client.HTTPConnection(GW, timeout=10)
    conn.request('POST', '/mcp-servers/order-service?sessionId=' + session,
                 body=payload, headers=HEADERS)
    res = conn.getresponse()
    status = res.status
    body = res.read().decode()
    conn.close()
    return status, body[:160]


def main():
    session = open_session()
    print('SESSION', session, flush=True)
    # initialize consumes 1 token of the 3 QPS bucket; wait for the 1-second
    # window to reset before the burst so the measurement starts cleanly.
    status, body = send_one(session, json.dumps({
        'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
            'protocolVersion': '2025-03-26', 'capabilities': {},
            'clientInfo': {'name': 'rate-limit-verify', 'version': '1'}}}).encode())
    print('INIT', status, body[:120], flush=True)
    time.sleep(1.1)

    results = []
    lock = threading.Lock()
    barrier = threading.Event()

    def worker():
        barrier.wait()
        while True:
            with lock:
                if len(results) >= REQUESTS:
                    return
                index = len(results)
                results.append((None, None))
            result = send_one(session, BODY)
            with lock:
                results[index] = result

    threads = [threading.Thread(target=worker, daemon=True) for _ in range(WORKERS)]
    for thread in threads:
        thread.start()
    started = time.monotonic()
    barrier.set()
    for thread in threads:
        thread.join(timeout=30)
    elapsed = time.monotonic() - started
    counts = collections.Counter(status for status, _ in results)
    print('BURST', dict(counts), 'elapsed=', round(elapsed, 3), 's', flush=True)
    print('SAMPLES', results[:6], flush=True)
    assert counts.get(200, 0) > 0, 'no requests passed the rate limit'
    assert counts.get(429, 0) > 0, 'rate limit did not trigger 429'
    print('RATE_LIMIT_429_OK', flush=True)


if __name__ == '__main__':
    main()
