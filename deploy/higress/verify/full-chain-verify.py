#!/usr/bin/env python3
"""Nacos 3.2.4 + Higress 2.2.8 live end-to-end verification of a legacy REST service
bridged to MCP without changing the service's own code.

Live environment used for verification (2026-12-26):
  - higress-verify container (higress/all-in-one:2.2.8), host ports 18080/18001/18443
  - mcp-verify-redis container (redis:7-alpine), 172.17.0.3:6379, configured in
    ConfigMap higress-config -> mcpServer.redis.address for golang-filter-mcp-session
  - minimal-order-service.py running inside higress-verify on 172.17.0.2:18082
  - McpBridge default -> static order-service (172.17.0.2:18082:80), nacos3 registry
  - Ingress mcp-server-order-service.internal (/mcp-servers/order-service,
    higress.io/destination=order-service.static:80)
  - mcp-server WasmPlugin 2.0.3 with tools generated from OpenAPI 3.0.3 (order-openapi.json)
  - key-auth WasmPlugin 2.0.0 (keys=[x-api-key], credentials=[demo-secret-key], global_auth)
  - Nacos 3.2.4 AI MCP registry /nacos/v3/admin/ai/mcp registering order-service 1.0.0

With key-auth enabled, every MCP request must carry x-api-key; omitting it returns 401.
"""
import http.client
import json
import threading
import time
import urllib.request

GW = '127.0.0.1:8080'
NACOS = 'http://192.168.10.11:8848/nacos/v3/admin/ai/mcp'
API_KEY = 'demo-secret-key'
_HEADERS = {'x-api-key': API_KEY}
q = []
ev = threading.Event()
sid = ''


def listen():
    req = urllib.request.Request('http://' + GW + '/mcp-servers/order-service/sse',
                                 headers={'Accept': 'text/event-stream', **_HEADERS})
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            for raw in r:
                line = raw.decode().strip()
                if line.startswith('data: '):
                    d = line[6:]
                    if not ev.is_set() and 'sessionId' in d:
                        global sid
                        sid = d
                        ev.set()
                        print('ENDPOINT', d, flush=True)
                        continue
                    if ev.is_set():
                        q.append(d)
                        print('SSE', d[:250], flush=True)
    except Exception as e:
        print('SSE ERR', e, flush=True)


threading.Thread(target=listen, daemon=True).start()
assert ev.wait(10), 'no session endpoint'
time.sleep(0.3)
session = sid.split('sessionId=')[-1]


def rpc(obj):
    c = http.client.HTTPConnection(GW, timeout=10)
    c.request('POST', '/mcp-servers/order-service?sessionId=' + session,
              body=json.dumps(obj), headers={'Content-Type': 'application/json', **_HEADERS})
    r = c.getresponse()
    b = r.read().decode()
    print('RPC', obj['method'], r.status, b[:400], flush=True)
    return json.loads(b) if b.strip().startswith('{') else None


rpc({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {
    'protocolVersion': '2025-03-26', 'capabilities': {},
    'clientInfo': {'name': 'full-chain-verify', 'version': '1'}}})
rpc({'jsonrpc': '2.0', 'method': 'notifications/initialized'})
time.sleep(0.2)
rpc({'jsonrpc': '2.0', 'id': 2, 'method': 'tools/list', 'params': {}})
res = rpc({'jsonrpc': '2.0', 'id': 3, 'method': 'tools/call',
           'params': {'name': 'query_order', 'arguments': {'orderId': '1001'}}})
assert not res['result'].get('isError'), 'query_order failed'
res2 = rpc({'jsonrpc': '2.0', 'id': 4, 'method': 'tools/call',
            'params': {'name': 'cancel_order', 'arguments': {'orderId': '1002', 'reason': 'full-chain-verify'}}})
assert not res2['result'].get('isError'), 'cancel_order failed'

detail = json.loads(urllib.request.urlopen(NACOS + '?mcpName=order-service&version=1.0.0', timeout=15).read())
assert detail['code'] == 0
names = [t['name'] for t in detail['data']['toolSpec']['tools']]
print('NACOS_DETAIL', names, detail['data']['toolSpec']['extensions']['platformEndpoint'], flush=True)
listing = json.loads(urllib.request.urlopen(NACOS + '/list?pageNo=1&pageSize=20', timeout=15).read())
print('NACOS_LIST total=', listing['data']['totalCount'], flush=True)
inst = json.loads(urllib.request.urlopen(
    'http://192.168.10.11:8848/nacos/v3/admin/ns/instance/list?serviceName=order-service&namespaceId=public&groupName=DEFAULT_GROUP',
    timeout=15).read())
print('NACOS_INSTANCES', [(x['ip'], x['port']) for x in inst['data']], flush=True)
print('FULL_CHAIN_OK', flush=True)
