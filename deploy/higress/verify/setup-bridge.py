#!/usr/bin/env python3
"""Bring up the live Higress 2.2.8 MCP order-service bridge for governance verification.

Run inside higress-verify container. Uses fixed bridge-network IP 172.28.0.2
(self) and 172.28.0.10 (Redis) so all internal plugin calls stay in-network.
"""
import json
import ssl
import urllib.request

BASE = 'https://127.0.0.1:18443'
NS = '/namespaces/higress-system'
CTX = ssl._create_unverified_context()


def call(method, path, obj=None):
    data = None if obj is None else json.dumps(obj).encode()
    req = urllib.request.Request(BASE + path, data=data, method=method,
                                 headers={'Content-Type': 'application/json'})
    try:
        with urllib.request.urlopen(req, context=CTX, timeout=20) as response:
            body = response.read().decode('utf-8', 'ignore')
            print(method, path, '=>', response.status, body[:220], flush=True)
            return response.status, (json.loads(body) if body else {})
    except urllib.error.HTTPError as exc:
        body = exc.read().decode('utf-8', 'ignore')
        print(method, path, '=> ERR', exc.code, body[:400], flush=True)
        return exc.code, {}


# 1. Enable MCP server + point golang-filter-mcp-session at bridge-local Redis.
_, cm = call('GET', '/api/v1' + NS + '/configmaps/higress-config')
higress_yaml = cm['data']['higress']
higress_yaml = higress_yaml.replace('address: redis-address:6379', 'address: 172.28.0.10:6379')
higress_yaml = higress_yaml.replace('enable: false', 'enable: true', 1)
cm['data']['higress'] = higress_yaml
call('PUT', '/api/v1' + NS + '/configmaps/higress-config', cm)

# 2. McpBridge static service entry for the REST order service on 172.28.0.2:18082.
_, bridge = call('GET', '/apis/networking.higress.io/v1' + NS + '/mcpbridges/default')
bridge['spec']['registries'] = [
    {'type': 'static', 'name': 'higress-console', 'domain': '127.0.0.1:8001', 'port': 80},
    {'type': 'static', 'name': 'order-service', 'domain': '172.28.0.2:18082'},
    {'type': 'static', 'name': 'approval-service', 'domain': '172.28.0.2:18083'},
]
call('PUT', '/apis/networking.higress.io/v1' + NS + '/mcpbridges/default', bridge)

# 3. MCP route ingress.
ingress = {
    'apiVersion': 'networking.k8s.io/v1', 'kind': 'Ingress',
    'metadata': {
        'name': 'mcp-server-order-service.internal', 'namespace': 'higress-system',
        'labels': {
            'higress.io/domain_higress-default-domain': 'true',
            'higress.io/resource-definer': 'higress',
            'higress.io/internal': 'true',
            'higress.io/biz-type': 'mcp-server',
            'higress.io/mcp-server-type': 'OPEN_API',
        },
        'annotations': {
            'higress.io/destination': 'order-service.static:80',
            'higress.io/mcp-server': 'true',
            'higress.io/mcp-server-match-rule-domains': '*',
            'higress.io/mcp-server-match-rule-type': 'prefix',
            'higress.io/mcp-server-match-rule-value': '/mcp-servers/order-service',
            'higress.io/resource-description': 'Minimal legacy REST order-service bridged to MCP',
        },
    },
    'spec': {
        'ingressClassName': 'higress',
        'rules': [{'http': {'paths': [{
            'path': '/mcp-servers/order-service', 'pathType': 'Prefix',
            'backend': {'resource': {'apiGroup': 'networking.higress.io',
                                     'kind': 'McpBridge', 'name': 'default'}},
        }]}}],
    },
}
call('DELETE', '/apis/networking.k8s.io/v1' + NS + '/ingresses/mcp-server-order-service.internal')
call('POST', '/apis/networking.k8s.io/v1' + NS + '/ingresses', ingress)

# 4. mcp-server WasmPlugin 2.0.3 with OpenAPI-generated tools.
with open('/tmp/order-mcp.yaml', 'r', encoding='utf-8') as config_file:
    raw_lines = [line.rstrip('\n') for line in config_file]
tools = []
current_tool = None
current_section = None
for line in raw_lines:
    stripped = line.strip()
    if stripped.startswith('- name: ') and line.startswith('  - '):
        current_tool = {'name': stripped.split(': ', 1)[1].strip(), 'args': [], 'requestTemplate': {}, 'responseTemplate': {}}
        tools.append(current_tool)
        current_section = None
    elif current_tool and stripped.startswith('description: '):
        current_tool['description'] = stripped.split(': ', 1)[1].strip()
    elif current_tool and stripped == 'args:':
        current_section = 'args'
    elif current_tool and stripped == 'requestTemplate:':
        current_section = 'request'
    elif current_tool and stripped.startswith('url: ') and current_section == 'request':
        current_tool['requestTemplate']['url'] = stripped.split(': ', 1)[1].strip().replace(
            '127.0.0.1:18082', '172.28.0.2:18082')
    elif current_tool and stripped.startswith('method: ') and current_section == 'request':
        current_tool['requestTemplate']['method'] = stripped.split(': ', 1)[1].strip()
cfg = {'server': {'name': 'order-service'}, 'tools': tools}
plugin = {
    'apiVersion': 'extensions.higress.io/v1alpha1', 'kind': 'WasmPlugin',
    'metadata': {
        'name': 'mcp-server-order-service.internal', 'namespace': 'higress-system',
        'labels': {
            'higress.io/internal': 'true',
            'higress.io/resource-definer': 'higress',
            'higress.io/wasm-plugin-built-in': 'true',
            'higress.io/wasm-plugin-category': 'ai',
            'higress.io/wasm-plugin-name': 'mcp-server',
            'higress.io/wasm-plugin-version': '2.0.3',
        },
    },
    'spec': {
        'url': 'http://localhost:8002/plugins/mcp-server/2.0.3/plugin.wasm',
        'phase': 'AUTHN', 'priority': 100, 'failStrategy': 'FAIL_OPEN',
        'matchRules': [{'ingress': ['mcp-server-order-service.internal'], 'config': cfg}],
    },
}
call('DELETE', '/apis/extensions.higress.io/v1alpha1' + NS + '/wasmplugins/mcp-server-order-service.internal')
call('POST', '/apis/extensions.higress.io/v1alpha1' + NS + '/wasmplugins', plugin)

# 5. key-auth WasmPlugin 2.0.0.
key_auth = {
    'apiVersion': 'extensions.higress.io/v1alpha1', 'kind': 'WasmPlugin',
    'metadata': {'name': 'key-auth.internal', 'namespace': 'higress-system',
                 'labels': {'higress.io/wasm-plugin-name': 'key-auth',
                            'higress.io/wasm-plugin-version': '2.0.0',
                            'higress.io/wasm-plugin-category': 'auth'}},
    'spec': {
        'url': 'http://localhost:8002/plugins/key-auth/2.0.0/plugin.wasm',
        'phase': 'AUTHN', 'priority': 310, 'failStrategy': 'FAIL_OPEN',
        'defaultConfig': {'in_header': True, 'keys': ['x-api-key'],
                          'credentials': ['demo-secret-key'], 'global_auth': True},
    },
}
call('DELETE', '/apis/extensions.higress.io/v1alpha1' + NS + '/wasmplugins/key-auth.internal')
call('POST', '/apis/extensions.higress.io/v1alpha1' + NS + '/wasmplugins', key_auth)
print('BRIDGE_SETUP_DONE', flush=True)
