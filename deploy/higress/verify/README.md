# 存量 REST → Higress MCP → Nacos 3.2.4 全链路与治理插件实服验证

本目录保存 2026-12-26 在本地真实容器环境跑通的**存量 REST 服务零改造接入 AI** 全链路验证资产。

## 环境拓扑（实服）

| 组件 | 实例 / 地址 | 说明 |
|---|---|---|
| 存量 REST 后端 | `minimal-order-service.py`，`higress-verify` 容器内 `172.17.0.2:18082` | 零 MCP 感知的最小订单服务：`GET /openapi.json`、`GET /api/orders/{orderId}`、`POST /api/orders/{orderId}/cancel` |
| OpenAPI 3.0.3 | `order-openapi.json` | 官方转换器 `/app/tools/mcp/openapiToMcpserver.sh` 输出 `mcp-server-generated.yaml` |
| Higress 2.2.8 | `higress-verify`（`all-in-one:2.2.8`，宿主 `18080`/`18001`/`18443`） | `McpBridge` + `Ingress` + `mcp-server` WasmPlugin 2.0.3 + `golang-filter-mcp-session` |
| Redis 会话存储 | `mcp-verify-redis`（`redis:7-alpine`，`172.17.0.3:6379`） | `higress-config` ConfigMap `mcpServer.redis.address`；实测生成 `mcp-server-session:v1:...` 键 |
| 认证插件 | `key-auth.internal`（`key-auth` WasmPlugin 2.0.0） | `keys=[x-api-key]` + `credentials=[demo-secret-key]` + `global_auth=true`，全网关生效 |
| 五级限流插件 | `mcp-cluster-five-dim-rate-limit.internal`（`cluster-key-rate-limit` WasmPlugin 2.0.5） | `rule_name=mcp-five-dim-v1`、`redis.service_name=redis.static`（McpBridge + Ingress）；`rule_items` 5 条按 `x-api-key`/`x-tenant-id`/`x-agent-id`/`x-user-id`/`x-tool-name`，`FIVE_DIM_RATE_LIMIT_OK` |
| 原单维限流插件 | `mcp-key-rate-limit.internal`（`key-rate-limit` WasmPlugin 2.0.1） | `limit_by_header=x-api-key`、`query_per_second=3`；12 并发突发 `200:3 / 429:9`（当前实服阈值调到 50 QPS 以让五维压测可见） |
| HITL 审批插件 | `hitl-ext-auth.internal`（`ext-auth` WasmPlugin 2.0.5） | `forward_auth` → `approval-service.static:18083/api/v1/approvals/check`；`match_rule_headers=[{name: x-approval-token, exists: false}]` + `with_request_body: true`，回调按 JSON-RPC `params.name` 仅拦 `cancel_order`；`HITL_TOOL_CONVERGENCE_OK` |
| Nacos 3.2.4 控制面 | `192.168.10.11:8848/nacos/v3/admin/ai/mcp` | 登记 `order-service` 1.0.0、`query_order`/`cancel_order` 工具与 SSE 端点 |

## 一键复跑

在 `higress-verify` 容器内执行：

```bash
python3 minimal-order-service.py &      # 若未运行
docker cp deploy/higress/verify/full-chain-verify.py higress-verify:/tmp/full-chain-verify2.py
docker exec higress-verify python3 /tmp/full-chain-verify2.py
```

预期输出含：

```
ENDPOINT /mcp-servers/order-service?sessionId=...
RPC initialize 200
RPC notifications/initialized 202
RPC tools/list 200
RPC tools/call 200  (query_order -> PAID 99.00)
RPC tools/call 200  (cancel_order -> CANCELLED)
NACOS_DETAIL ['query_order', 'cancel_order'] http://127.0.0.1:18080/mcp-servers/order-service/sse
NACOS_LIST total= 1
NACOS_INSTANCES [('127.0.0.1', 18080)]
FULL_CHAIN_OK
```

带 `x-api-key: demo-secret-key` 才可通过；不带 / 错误 key 时网关返回 401（实测）。

## 限流与 HITL 插件复跑

在 `higress-verify` 容器内：

```bash
python3 minimal-order-service.py &                  # 若未运行
python3 hitl-approval-service.py &                   # 审批回调，默认 18083；可选端口参数如 18084
cp key-rate-limit-wasmplugin.json /tmp/rl.json
python3 - <<'PY'                                     # 安装限流插件（apiserver 仅接受 JSON）
import ssl, urllib.request
body = open('/tmp/rl.json', 'rb').read()
req = urllib.request.Request(
    'https://127.0.0.1:18443/apis/extensions.higress.io/v1alpha1/namespaces/higress-system/wasmplugins',
    data=body, method='POST', headers={'Content-Type': 'application/json'})
print(urllib.request.urlopen(req, context=ssl._create_unverified_context(), timeout=8).status)
PY
python3 probe-hitl.py                                # mode=token：无令牌 403、带令牌 200
curl -s 'http://127.0.0.1:18083/admin/mode?mode=allow'
python3 verify-rate-limit.py                         # 12 并发 3 QPS：200:3 / 429:9
curl -s 'http://127.0.0.1:18083/admin/mode?mode=token'
python3 hitl-approval-service.py 18084 &             # 独立端口跑审批契约探针
python3 probe-approval-contract.py
```

预期：`probe-hitl.py` 无令牌 `403 {"allowed": false, "decision": "deny"}`，带 `x-approval-token: demo-approved-token` `200`；`verify-rate-limit.py` 输出 `BURST {200: 3, 429: 9}` 与 `RATE_LIMIT_429_OK`；`probe-approval-contract.py` 在 `deny`/`token`/`allow` 三模式下分别返回 403/403/200。

网关日志佐证：`via_wasm::higress-system.mcp-key-rate-limit.internal::Too_many_requests`（429）、`via_wasm::higress-system.mcp-cluster-five-dim-rate-limit.internal::cluster-key-rate-limit.rejected`（429）、`via_wasm::higress-system.hitl-ext-auth.internal::ext-auth.unauthorized`（403）。

## 五级维度限流与 HITL 按工具名收敛复跑（2026-12-28）

```bash
python3 verify-five-dim-rate-limit.py     # FIVE_DIM_RATE_LIMIT_OK
python3 verify-hitl-convergence.py        # HITL_TOOL_CONVERGENCE_OK
```

`verify-five-dim-rate-limit.py` 要求 `redis.static` 条目与 `/` Ingress 已存在（见 `setup-bridge.py` 的 McpBridge 拓扑，本轮追加 `redis` 静态条目 `172.28.0.10:6379` + `redis.internal` Ingress `higress.io/destination: redis.static:80`）。每维 4 线程并发 8 个 `tools/list`，阈值 2 QPS 命中 `{200: 2, 429: 6}`，未命中维度 `{200: 8}`；维度间间隔 1.1s 让 Redis 计数器回填；脚本会先把审批服务切 `mode=allow` 以隔离 HITL。

`verify-hitl-convergence.py` 会把审批服务切到 `mode=token`：`tools/list 200`、`query_order 200 (PAID)`、`cancel_order` 无令牌 `403 {"allowed": false, "decision": "deny"}`、带 `x-approval-token: demo-approved-token` `200`。`ext-auth` 2.0.5 的 `match_rule_headers` 只支持 `{name, exists}` 存在性判断，`headers_to_add.x-mcp-tool` 必须为空字符串（否则所有请求的工具名被写死）。

熔断与重试幂等键：Higress 2.2.8 无对应内置插件，`EnvoyFilter`/Ingress 注解仅被 API 接受、无数据面生效证据，仍属平台侧样例（见 `docs/known-limitations.md` 九-C）。

## 实服关键事实（与平台部署样例的差异）

- `McpBridge`（`networking.higress.io/v1`）真实字段为 `spec.registries[]`，静态注册项 `domain` 需含端口、`port` 为 Envoy cluster 端口；Ingress 注解 `higress.io/destination: order-service.static:80` 必须与该 cluster 端口一致，否则上游 503。
- `mcp-server` WasmPlugin 的 `matchRules[].config.tools[]` 由 `openapiToMcpserver.sh` 生成；`requestTemplate.url` 为后端绝对地址，工具调用由 Envoy cluster `outbound|80||order-service.static` 转发到 `172.17.0.2:18082`。
- `golang-filter-mcp-session` 依赖 `higress-config` 中 `mcpServer.redis`；SSE GET 建会话、POST RPC 走 SSE 数据通道回传，Redis 中存在 `mcp-server-session:v1:...` 键。
- `key-auth` 2.0.0 必须同时配置 `keys`（header 名）与 `credentials`/`consumers`，仅配置 `consumers` 会触发 `at least one key has to be configured for a rule` 导致插件加载失败。
- `request-block` 的 `block_urls` 对 `/debug/config_dump` 等普通 GET 生效（403），但不拦截 `golang-filter-mcp-session` 接管的 `/mcp-servers/.../sse` 长连接；`mcp-server` 插件本身在 `AUTHN` 阶段先于 `key-auth`（priority 100 < 310）处理 MCP 请求。
