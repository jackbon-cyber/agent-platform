#!/usr/bin/env python3
"""Diagnostic: raw POST with explicit ext-auth decision headers."""

import http.client
import json

BODY = json.dumps({
    'jsonrpc': '2.0', 'id': 9, 'method': 'tools/call',
    'params': {'name': 'cancel_order', 'arguments': {'orderId': '1002', 'reason': 'deny-test'}},
}).encode()
HEADERS = {'x-api-key': 'demo-secret-key', 'Content-Type': 'application/json'}


def post(extra=None):
    conn = http.client.HTTPConnection('127.0.0.1', 8080, timeout=10)
    conn.request('POST', '/mcp-servers/order-service?sessionId=none',
                 body=BODY, headers={**HEADERS, **(extra or {})})
    res = conn.getresponse()
    print('STATUS', res.status, 'HDRS', res.getheaders(), 'BODY', res.read().decode()[:300], flush=True)


post()
post({'x-approval-token': 'demo-approved-token'})
