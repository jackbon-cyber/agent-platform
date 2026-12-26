#!/usr/bin/env python3
"""Minimal legacy REST order service used by live full-chain verification.

It deliberately has zero MCP awareness; its OpenAPI 3.0.3 contract
(order-openapi.json) is what Higress converts into MCP tools.
Endpoints: GET /health, GET /openapi.json, GET /api/orders/{orderId},
POST /api/orders/{orderId}/cancel (body: {"reason": "..."}).
"""
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 18082
ORDERS = {
    '1001': {'orderId': '1001', 'status': 'PAID', 'amount': '99.00', 'owner': 'u-1'},
    '1002': {'orderId': '1002', 'status': 'PAID', 'amount': '12.50', 'owner': 'u-2'},
}
OPENAPI = {
    'openapi': '3.0.3',
    'info': {'title': 'order-service', 'version': '1.0.0'},
    'paths': {
        '/api/orders/{orderId}': {'get': {
            'operationId': 'query_order', 'summary': 'Query an order by id',
            'parameters': [{'name': 'orderId', 'in': 'path', 'required': True, 'schema': {'type': 'string'}}],
            'responses': {'200': {'description': 'order'}}}},
        '/api/orders/{orderId}/cancel': {'post': {
            'operationId': 'cancel_order', 'summary': 'Cancel an order (high risk)',
            'parameters': [{'name': 'orderId', 'in': 'path', 'required': True, 'schema': {'type': 'string'}}],
            'requestBody': {'required': True, 'content': {'application/json': {'schema': {
                'type': 'object', 'properties': {'reason': {'type': 'string'}}, 'required': ['reason']}}}},
            'responses': {'200': {'description': 'cancelled'}}}},
    },
}


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        sys.stderr.write('[order-service] %s %s\n' % (self.address_string(), fmt % args))
        sys.stderr.flush()

    def _json(self, code, obj):
        b = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        p = urlparse(self.path).path
        if p == '/health':
            self._json(200, {'status': 'UP', 'service': 'order-service'})
        elif p == '/openapi.json':
            self._json(200, OPENAPI)
        elif p.startswith('/api/orders/') and p.count('/') == 3:
            order = ORDERS.get(p.rsplit('/', 1)[-1])
            self._json(200, order) if order else self._json(404, {'error': 'order not found'})
        else:
            self._json(404, {'error': 'not found'})

    def do_POST(self):
        p = urlparse(self.path).path
        n = int(self.headers.get('Content-Length') or 0)
        try:
            body = json.loads((self.rfile.read(n) if n else b'{}').decode() or '{}')
        except Exception:
            body = {}
        parts = p.strip('/').split('/')
        if len(parts) == 4 and parts[0] == 'api' and parts[1] == 'orders' and parts[3] == 'cancel':
            order = ORDERS.get(parts[2])
            if not order:
                self._json(404, {'error': 'order not found'})
                return
            if not body.get('reason'):
                self._json(400, {'error': 'reason is required'})
                return
            order['status'] = 'CANCELLED'
            order['cancelReason'] = body['reason']
            self._json(200, {'ok': True, 'orderId': parts[2], 'status': 'CANCELLED', 'reason': body['reason']})
        else:
            self._json(404, {'error': 'not found'})


if __name__ == '__main__':
    ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
