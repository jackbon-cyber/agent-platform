#!/usr/bin/env python3
"""Inspect Envoy ECDS entry for the HITL ext-auth WasmPlugin."""

import json
import urllib.request

data = json.loads(urllib.request.urlopen('http://127.0.0.1:15000/config_dump', timeout=15).read())
for cfg in data.get('configs', []):
    if 'hitl' in cfg.get('name', ''):
        print('ECDS_NAME', cfg['name'])
        print(json.dumps(cfg.get('typed_config', {}), indent=2)[:3000])
