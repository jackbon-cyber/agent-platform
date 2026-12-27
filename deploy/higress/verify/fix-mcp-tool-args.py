import json
import ssl
import urllib.request

BASE = 'https://127.0.0.1:18443/apis/extensions.higress.io/v1alpha1/namespaces/higress-system/wasmplugins/'
CTX = ssl._create_unverified_context()
NAME = 'mcp-server-order-service.internal'
with open('/tmp/order-mcp.yaml', 'r', encoding='utf-8') as f:
    lines = [line.rstrip('\n') for line in f]
tools = []
current = None
section = None
for line in lines:
    stripped = line.strip()
    if stripped.startswith('- name: ') and line.startswith('  - '):
        current = {'name': stripped.split(': ', 1)[1].strip(), 'description': '',
                   'args': [], 'requestTemplate': {'method': 'GET', 'url': ''},
                   'responseTemplate': {}}
        tools.append(current)
        section = None
    elif current and stripped.startswith('description: '):
        current['description'] = stripped.split(': ', 1)[1].strip().strip('"')
    elif current and stripped == 'args:':
        section = 'args'
    elif current and stripped == 'requestTemplate:':
        section = 'request'
    elif current and stripped.startswith('- key: ') and section == 'args':
        pass
    elif current and stripped.startswith('name: ') and section == 'args':
        arg_type = 'string'
        arg_pos = 'query'
        arg_desc = ''
        current['args'].append({'name': stripped.split(': ', 1)[1].strip(),
                                'description': arg_desc, 'type': arg_type,
                                'required': True, 'position': arg_pos})
    elif current and stripped.startswith('url: ') and section == 'request':
        current['requestTemplate']['url'] = stripped.split(': ', 1)[1].strip().replace(
            '127.0.0.1:18082', '172.28.0.2:18082')
    elif current and stripped.startswith('method: ') and section == 'request':
        current['requestTemplate']['method'] = stripped.split(': ', 1)[1].strip()

# Fix argument metadata from order-openapi.json (path orderId, body reason).
for tool in tools:
    if tool['name'] == 'query_order':
        tool['args'] = [{'name': 'orderId', 'description': 'Order identifier',
                         'type': 'string', 'required': True, 'position': 'path'}]
    elif tool['name'] == 'cancel_order':
        tool['args'] = [
            {'name': 'orderId', 'description': 'Order identifier',
             'type': 'string', 'required': True, 'position': 'path'},
            {'name': 'reason', 'description': 'Cancellation reason',
             'type': 'string', 'required': True, 'position': 'body'},
        ]

cfg = {'server': {'name': 'order-service'}, 'tools': tools}
body = {
    'apiVersion': 'extensions.higress.io/v1alpha1', 'kind': 'WasmPlugin',
    'metadata': {'name': NAME, 'namespace': 'higress-system',
                 'labels': {'higress.io/internal': 'true',
                            'higress.io/resource-definer': 'higress',
                            'higress.io/wasm-plugin-built-in': 'true',
                            'higress.io/wasm-plugin-category': 'ai',
                            'higress.io/wasm-plugin-name': 'mcp-server',
                            'higress.io/wasm-plugin-version': '2.0.3'}},
    'spec': {'url': 'http://localhost:8002/plugins/mcp-server/2.0.3/plugin.wasm',
             'phase': 'AUTHN', 'priority': 100, 'failStrategy': 'FAIL_OPEN',
             'matchRules': [{'ingress': ['mcp-server-order-service.internal'], 'config': cfg}]},
}
req = urllib.request.Request(BASE + NAME, data=json.dumps(body).encode(), method='PUT',
                             headers={'Content-Type': 'application/json'})
with urllib.request.urlopen(req, context=CTX, timeout=15) as r:
    print('PUT', NAME, r.status, r.read().decode()[:200])
print(json.dumps(cfg, indent=1))
