#!/bin/sh
# 在 Gitea 容器内完成闭环验证所需的全部准备：管理员账号、访问令牌、仓库。
#
# <b>为什么这个脚本存在</b>：
# 编排文件里的 platform 服务需要三样东西 —— 访问令牌、仓库属主、仓库名。
# 而这三样东西<b>没有任何自动化手段能自己长出来</b>：
# Gitea 的令牌明文只在创建时返回一次，事后只能看到末八位；
# 仓库必须先有属主才能建。
# 如果不自动准备，编排起来后 Git 平台必然走<b>降级实现</b> ——
# 而降级是「合法」的部署形态，平台不会报错，
# 于是「编排跑通了」与「闭环真的接了 Git 平台」成了两件事。
#
# <b>为什么用 CLI 而不用 HTTP API</b>：
# CLI 不依赖服务端的 API 权限配置，且在 INSTALL_LOCK 关闭注册的环境下依然可用。
#
# <b>为什么必须用 LF 行尾</b>：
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
#
# <b>为什么 GITEA_URL 可覆盖</b>：
# 本脚本可能在<b>Gitea 容器内</b>执行（localhost），
# 也可能在<b>另一个容器内</b>执行（服务名 gitea）——
# 后者必须能覆盖地址，否则会对着自己的 3000 端口空等。
#
# 用法：
#   sh /provision/gitea-provision.sh <admin-user> <admin-password> <repo-owner> <repo-name>
#
# 输出约定：最后一行打印 "<TOKEN>" —— 调用方据此取回令牌明文。
set -e
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY ALL_PROXY all_proxy

ADMIN_USER="${1:?需要管理员用户名}"
ADMIN_PASSWORD="${2:?需要管理员密码}"
REPO_OWNER="${3:?需要仓库属主}"
REPO_NAME="${4:?需要仓库名}"
TOKEN_NAME=loop-automation
GITEA_URL="${GITEA_URL:-http://localhost:3000}"

# -------------------------------------------------------------------------------------
# 降权包装
# -------------------------------------------------------------------------------------
# <b>为什么用包装函数而不是把 su 直接串进命令行</b>：
# BusyBox 的 su 只接受 `su -c '命令'` 这一种形式，
# 且命令里的参数会被当作 su 自己的参数解析 ——
# `su git -c env ...` 会被理解成 `su -username`，
# 报错是「unrecognized option: username」，指向的是命令行语法而不是身份问题。
# 包装函数把整条命令收敛成一个字符串再交给 su，避开这层解析。
if [ "$(id -u)" = "0" ]; then
    gitea_cli() {
        su git -c "$*"
    }
else
    gitea_cli() {
        "$@"
    }
fi

# <b>为什么 CLI 要显式指定配置与工作目录</b>：
# Gitea 的 CLI 从 /data/gitea 下读配置与数据库。
# 容器的工作目录不同，CLI 就会对着一个空的数据库操作 ——
# 建出来的账号在真正的 Gitea 那边根本不存在，
# 而报错是「账号已存在」或干脆成功，指向的方向完全不对。
export GITEA_WORK_DIR=/data/gitea
export GITEA_CUSTOM=/data/gitea

# -------------------------------------------------------------------------------------
# 一、管理员账号
# -------------------------------------------------------------------------------------
# <b>为什么先查再建</b>：脚本必须可重复执行 ——
# 编排卷是持久的，第二次跑时账号已存在，此时「创建」会失败并中断整个脚本。
echo "--- ensure admin user ---"
if gitea_cli gitea admin user list 2>/dev/null \
        | awk '{print $2}' | grep -qx "${ADMIN_USER}"; then
    echo "admin user exists: ${ADMIN_USER}"
    gitea_cli gitea admin user change-password \
        --username "${ADMIN_USER}" --password "${ADMIN_PASSWORD}" \
        --must-change-password=false >/dev/null 2>&1 || true
else
    gitea_cli gitea admin user create --username "${ADMIN_USER}" \
        --password "${ADMIN_PASSWORD}" \
        --email "${ADMIN_USER}@example.com" \
        --admin --must-change-password=false
fi

# -------------------------------------------------------------------------------------
# 二、访问令牌
# -------------------------------------------------------------------------------------
# <b>为什么走 HTTP API 而不是 CLI</b>：
# `gitea admin user generate-access-token` 的输出格式随版本变化，
# 解析它需要匹配 CLI 的日志噪声；而 API 返回的是纯 JSON，解析稳定。
AUTH=$(printf '%s:%s' "${ADMIN_USER}" "${ADMIN_PASSWORD}" | base64 | tr -d '\n')

echo "--- delete existing token ---"
# <b>为什么要删「所有」同名令牌，而不只是第一个</b>：
# 列表接口返回的是全部令牌，之前的运行可能已经建过不止一个。
# 只删第一个的话，第二次创建会撞上「name has been used already」——
# 而这个报错指向「名字冲突」，不指向「令牌是上一次运行留下的残留」。
#
# <b>为什么按名字过滤而不是按 id 删</b>：
# 令牌明文不可取回，因此每次运行都必须重建同名令牌。
# 按名字过滤能保证「同名令牌只剩一个」，与重建语义一致。
TOKEN_LIST=$(curl -s --noproxy '*' -H "Authorization: Basic ${AUTH}" \
    "${GITEA_URL}/api/v1/users/${ADMIN_USER}/tokens")
TOKEN_IDS=$(printf '%s' "${TOKEN_LIST}" \
    | tr '{' '\n' \
    | grep -F "\"name\":\"${TOKEN_NAME}\"" \
    | sed -n 's/.*"id":\([0-9]*\).*/\1/p')
for id in ${TOKEN_IDS}; do
    curl -s --noproxy '*' -o /dev/null -w "delete_token_${id}=%{http_code}\n" \
        -X DELETE -H "Authorization: Basic ${AUTH}" \
        "${GITEA_URL}/api/v1/users/${ADMIN_USER}/tokens/${id}"
done
if [ -z "${TOKEN_IDS}" ]; then
    echo "no existing token named ${TOKEN_NAME}"
fi

echo "--- create token ---"
cat > /tmp/token-request.json <<JSON
{"name":"${TOKEN_NAME}","scopes":["all"]}
JSON
TOKEN_RESPONSE=$(curl -s --noproxy '*' \
    -H "Authorization: Basic ${AUTH}" \
    -H 'Content-Type: application/json' \
    --data-binary @/tmp/token-request.json \
    "${GITEA_URL}/api/v1/users/${ADMIN_USER}/tokens")
TOKEN=$(printf '%s' "${TOKEN_RESPONSE}" | sed -n 's/.*"sha1":"\([^"]*\)".*/\1/p')
if [ -z "${TOKEN}" ]; then
    echo "token creation failed: ${TOKEN_RESPONSE}" >&2
    exit 1
fi

# -------------------------------------------------------------------------------------
# 三、仓库
# -------------------------------------------------------------------------------------
# <b>为什么仓库要显式建</b>：适配器的提单与提交修复都指向一个已存在的仓库，
# 仓库不存在时提单会失败 —— 而失败发生在闭环流程的中段，
# 错误信息（"repository not found"）指不到「编排少了准备步骤」。
echo "--- ensure repository ---"
REPO_CHECK=$(curl -s --noproxy '*' -o /dev/null -w '%{http_code}' \
    -H "Authorization: token ${TOKEN}" \
    "${GITEA_URL}/api/v1/repos/${REPO_OWNER}/${REPO_NAME}")
if [ "${REPO_CHECK}" != "200" ]; then
    curl -s --noproxy '*' -o /dev/null -w 'create_repo_code=%{http_code}\n' \
        -X POST \
        -H "Authorization: token ${TOKEN}" \
        -H 'Content-Type: application/json' \
        -d "{\"name\":\"${REPO_NAME}\",\"auto_init\":true,\"private\":false}" \
        "${GITEA_URL}/api/v1/user/repos"
fi

# -------------------------------------------------------------------------------------
# 四、回传令牌明文
# -------------------------------------------------------------------------------------
# <b>为什么用固定前缀</b>：调用方要能从输出里可靠地取出令牌，
# 而 Gitea 的其他输出里也可能出现类似字符串 —— 前缀让取值无歧义。
echo "LOOP_GITEA_TOKEN=${TOKEN}"
