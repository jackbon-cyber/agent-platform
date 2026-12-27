#!/usr/bin/env python3
"""Live MCP full-chain check against the Higress 2.2.8 order-service bridge (no Nacos)."""
import collections
import http.client
import json
import threading
import time
import urllib.request

GW = '127.0.0.1:8080'
API_KEY = 'demo-secret-key'
HEADERS = {'x-api-key': API_KEY, 'Content-Type': 'application/json'}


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

    threading.Thread(target=listen, daemon=True).start()
    assert event.wait(10), 'no MCP session endpoint'
    time.sleep(0.2)
    return sid


def rpc(session, payload, extra_headers=None):
    conn = http.client.HTTPConnection(GW, timeout=10)
    headers = dict(HEADERS)
    if extra_headers:
        headers.update(extra_headers)
    conn.request('POST', '/mcp-servers/order-service?sessionId=' + session,
                 body=json.dumps(payload), headers=headers)
    res = conn.getresponse()
    status = res.status
    body = res.read().decode()
    conn.close()
    return status, body


def call_tool(session, name, arguments, extra_headers=None):
    status, body = rpc(session, {
        'jsonrpc': '2.0', 'id': 10, 'method': 'tools/call',
        'params': {'name': name, 'arguments': arguments},
    }, extra_headers)
    parsed = json.loads(body) if body.strip().startswith('{') else {}
    return status, parsed, body


def main():
    session = open_session()
    print('SESSION', session, flush=True)
    status, body = rpc(session, {'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
        'protocolVersion': '2025-03-26', 'capabilities': {},
        'clientInfo': {'name': 'governance-verify', 'version': '1'}}})
    print('INITIALIZE', status, body[:160], flush=True)
    rpc(session, {'jsonrpc': '2.0', 'method': 'notifications/initialized'})
    status, body = rpc(session, {'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list', 'params': {}})
    tools = json.loads(body).get('result', {}).get('tools', [])
    print('TOOLS', status, [t['name'] for t in tools], flush=True)
    status, result, _ = call_tool(session, 'query_order', {'orderId': '1001'})
    print('QUERY_ORDER', status, result.get('result', {}).get('content', [{}])[0].get('text'), flush=True)
    assert not result.get('result', {}).get('isError'), 'query_order failed'
    status, result, _ = call_tool(session, 'cancel_order',
                                  {'orderId': '1002', 'reason': 'governance-verify'})
    print('CANCEL_ORDER', status, result.get('result', {}).get('content', [{}])[0].get('text'), flush=True)
    assert not result.get('result', {}).get('isError'), 'cancel_order failed'
    print('MCP_BASELINE_OK', flush=True)


if __name__ == '__main__':
    main()
