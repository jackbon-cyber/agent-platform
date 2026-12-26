#!/usr/bin/env python3
"""Isolated HTTP probe of the HITL approval callback contract on a dedicated port."""

import http.client
import json

PORT = 18084
HEADERS = {'Content-Type': 'application/json', 'X-Mcp-Tool': 'cancel_order'}
BODY = json.dumps({'jsonrpc': '2.0', 'id': 9, 'method': 'tools/call',
                   'params': {'name': 'cancel_order',
                              'arguments': {'orderId': '1002', 'reason': 'isolated-probe'}}}).encode()


def post(path, extra=None):
    conn = http.client.HTTPConnection('127.0.0.1', PORT, timeout=8)
    conn.request('POST', path, body=BODY, headers={**HEADERS, **(extra or {})})
    res = conn.getresponse()
    print(path, 'headers=', res.getheaders(), 'body=', res.read().decode(), flush=True)


def get(path):
    conn = http.client.HTTPConnection('127.0.0.1', PORT, timeout=8)
    conn.request('GET', path)
    res = conn.getresponse()
    print('GET', path, res.status, res.read().decode(), flush=True)


get('/health')
get('/admin/mode?mode=deny')
post('/api/v1/approvals/check', {'X-Forwarded-Uri': '/mcp-servers/order-service?sessionId=abc'})
get('/admin/mode?mode=token')
post('/api/v1/approvals/check', {'X-Forwarded-Uri': '/mcp-servers/order-service?sessionId=abc'})
post('/api/v1/approvals/check', {'X-Forwarded-Uri': '/mcp-servers/order-service?sessionId=abc',
                                 'x-approval-token': 'demo-approved-token'})
