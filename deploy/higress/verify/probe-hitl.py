#!/usr/bin/env python3
"""Probe the live Higress ext-auth HITL callback with MCP tool calls."""

import http.client
import json
import threading
import time
import urllib.request

GW = '127.0.0.1:8080'
HEADERS = {'x-api-key': 'demo-secret-key'}
sid = ''
ev = threading.Event()


def listen():
    try:
        req = urllib.request.Request(
            'http://' + GW + '/mcp-servers/order-service/sse',
            headers={'Accept': 'text/event-stream', **HEADERS})
        with urllib.request.urlopen(req, timeout=12) as response:
            for raw in response:
                line = raw.decode().strip()
                if line.startswith('data: ') and 'sessionId' in line:
                    globals()['sid'] = line.split('sessionId=')[-1]
                    ev.set()
                    return
    except Exception as exc:
        print('SSE', exc, flush=True)


threading.Thread(target=listen, daemon=True).start()
assert ev.wait(8), 'no sid'
time.sleep(0.2)


def rpc(obj, extra_headers=None):
    conn = http.client.HTTPConnection(GW, timeout=10)
    extra_headers = dict(extra_headers or {})
    headers = dict(HEADERS)
    if extra_headers.get('x-approval-token'):
        headers['x-api-key'] = 'demo-secret-key'
    conn.request('POST', '/mcp-servers/order-service?sessionId=' + sid,
                 body=json.dumps(obj),
                 headers={'Content-Type': 'application/json', **headers, **extra_headers})
    response = conn.getresponse()
    body = response.read().decode()
    print('RPC', obj['method'], obj.get('params', {}).get('name'), response.status, body[:300], flush=True)
    return response.status, body


rpc({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
    'protocolVersion': '2025-03-26', 'capabilities': {},
    'clientInfo': {'name': 'hitl-probe', 'version': '1'}}})
rpc({'jsonrpc': '2.0', 'method': 'notifications/initialized'})
rpc({'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list', 'params': {}})
rpc({'jsonrpc': '2.0', 'id': 3, 'method': 'tools/call',
     'params': {'name': 'query_order', 'arguments': {'orderId': '1001'}}})
rpc({'jsonrpc': '2.0', 'id': 4, 'method': 'tools/call',
     'params': {'name': 'cancel_order', 'arguments': {'orderId': '1002', 'reason': 'hitl-probe'}}})
rpc({'jsonrpc': '2.0', 'id': 5, 'method': 'tools/call',
     'params': {'name': 'cancel_order', 'arguments': {'orderId': '1002', 'reason': 'hitl-probe'}}},
    {'x-approval-token': 'demo-approved-token'})


