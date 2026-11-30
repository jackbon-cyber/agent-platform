#!/bin/sh
# 在 Gitea 容器内重建 API 令牌并打印令牌明文。
#
# <b>为什么这个脚本必须用 LF 行尾</b>：
# Windows 上写出的文件是 CRLF，容器里的 sh 会把行尾的 \r 当成命令的一部分，
# 于是 `unset all_proxy\r` 报「bad variable name」，
# `curl -w '...\r'` 的格式串里也混进 \r —— 报错内容与真实原因毫无关系。
# 这类「错误信息指向别处」的问题，正是本脚本存在的原因。
#
# <b>为什么 body 走文件</b>：内联 JSON 经过 Windows PowerShell → docker exec → sh 多层转义会被改写
# （实测 {"name":...} 变成 [{name:...}]），服务端报的却是「JSON 语法错」——
# 真正的原因是 body 被转义破坏。
#
# <b>为什么先删再建</b>：Gitea 的令牌明文只在创建时返回一次，
# 之后列表接口只给末八位。已存在的同名令牌无法取回明文，
# 而适配器需要的是可用的令牌串 —— 因此只能删掉重建。
set -e
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY ALL_PROXY all_proxy
AUTH=$(printf 'loopadmin:LoopAdmin123!' | base64 | tr -d '\n')
TOKEN_NAME=loop-automation
cat > /tmp/token-request.json <<'JSON'
{"name":"loop-automation","scopes":["all"]}
JSON
echo "--- delete existing token ---"
TOKEN_ID=$(curl -s --noproxy '*' -H "Authorization: Basic ${AUTH}" http://localhost:3000/api/v1/users/loopadmin/tokens | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
echo "existing token id: ${TOKEN_ID}"
if [ -n "${TOKEN_ID}" ]; then
  curl -s --noproxy '*' -o /dev/null -w 'delete_code=%{http_code}\n' -X DELETE -H "Authorization: Basic ${AUTH}" "http://localhost:3000/api/v1/users/loopadmin/tokens/${TOKEN_ID}"
fi
echo "--- create token ---"
curl -s --noproxy '*' -w '\nhttp_code=%{http_code}\n' -X POST -H "Authorization: Basic ${AUTH}" -H 'Content-Type: application/json' --data-binary @/tmp/token-request.json http://localhost:3000/api/v1/users/loopadmin/tokens
