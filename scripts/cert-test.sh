#!/usr/bin/env bash
# 用 Let's Encrypt 官方的测试证书机构 Pebble,在真实的 Kong 上检查签发和续期。
# 不需要域名和公网。在 .cert-test 目录里另起一套独立的网关,不影响正在运行的那一套,结束后自动删除。
# 加 --keep 保留环境,便于排查。
set -uo pipefail
cd "$(dirname "$0")/.." # 项目根目录
. ./scripts/lib/sandbox.sh
WORK=.cert-test
KEEP=${1:-}
BAD=unreachable.cert-test.example
ROOT=$PWD

finish() {
  if [[ $KEEP == --keep ]]; then
    echo "环境保留在 $WORK/deploy/dev,再次运行 ./scripts/cert-test.sh 时会自动清理"
  else
    cd "$ROOT" && sandbox_remove "$WORK"
  fi
}

sandbox_remove "$WORK"
trap finish EXIT
sandbox_create "$WORK"
sandbox_env "$WORK"
cd "$WORK/deploy/dev" || exit 1
echo "启动测试环境……"
if ! ./install.sh > install.log 2>&1; then tail -60 install.log; exit 1; fi
. "$ROOT/scripts/lib/api.sh"
start_backend || exit 1

status() { api GET "/sites/$SITE_ID/certificates"; }

echo "签发"
r=$(api POST /upstreams "{\"name\":\"web\",\"targets\":[\"$BACKEND:80\"]}"); check "登记后端" "$r" HTTP=201
r=$(api POST /sites "{\"name\":\"cert-test\",\"domains\":[\"$GOOD\",\"$BAD\"],\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"web\"}]}")
SITE_ID=$(id_of "$r"); check "添加站点" "$r" HTTP=201
check "签发前可以用 HTTP 访问" "$(wait_for 15 'Welcome to nginx' web http "$BAD")" "Welcome to nginx"
check "证书自动签发" "$(wait_for 90 "\"domain\":\"$GOOD\",\"state\":\"ACTIVE\"" status)" "\"domain\":\"$GOOD\",\"state\":\"ACTIVE\""
check "HTTP 跳转到 HTTPS" "$(wait_for 10 308 web http "$GOOD" -o /dev/null -w '%{http_code} %{redirect_url}')" "308 https://$GOOD/"
check "HTTPS 可以访问" "$(web https "$GOOD")" "Welcome to nginx"
first=$(cert_info)
check "Kong 使用新签发的证书" "$first" "Pebble"

echo "验证失败的域名"
check "记录失败原因" "$(wait_for 60 "\"domain\":\"$BAD\",\"state\":\"FAILED\"" status)" "\"domain\":\"$BAD\",\"state\":\"FAILED\""
check "仍然可以用 HTTP 访问" "$(web http "$BAD")" "Welcome to nginx"
check "15 分钟内不能手动重试" "$(api POST "/sites/$SITE_ID/certificates/retry")" HTTP=409

check "单个域名也有 15 分钟的间隔" "$(api POST "/sites/$SITE_ID/certificates/$BAD/retry")" '"errorCode":"RETRY_COOLDOWN"'
check "返回可以重试的时间" "$(api POST "/sites/$SITE_ID/certificates/$BAD/retry")" '"retryAt":"20'

echo "移除域名后保留证书"
check "移除域名" "$(api DELETE "/sites/$SITE_ID/domains/$GOOD")" HTTP=204
check "移除后不能访问" "$(wait_for 10 'no Route matched' web http "$GOOD")" "no Route matched"
check "重新绑定" "$(api POST "/sites/$SITE_ID/domains" "{\"domains\":[\"$GOOD\"]}")" '"status":"added"'
check "重新绑定后 HTTPS 立即可用" "$(wait_for 10 'Welcome to nginx' web https "$GOOD")" "Welcome to nginx"
check "使用原来的证书" "$(cert_info)" "$first"

echo "续期"
( while [[ ! -f stop ]]; do web https "$GOOD" -o /dev/null -w '%{http_code}\n'; done > requests.log 2>&1 ) & requests=$!
docker compose exec -T postgres psql -q -U gateway -d gateway \
  -c "update certificates set next_attempt_at = now() where domain = '$GOOD'" </dev/null
second=$first
for _ in {1..60}; do second=$(cert_info); [[ $second == *Pebble* && $second != "$first" ]] && break; sleep 1; done
sleep 2; touch stop; wait "$requests"
if [[ $second == *Pebble* && $second != "$first" ]]; then r=changed; else r=$second; fi
check "到期前自动更换证书" "$r" changed
bad_requests=$(grep -vc '^200$' requests.log)
check "续期期间 $(wc -l < requests.log | tr -d ' ') 次请求没有失败" "failed=$bad_requests;" "failed=0;"

echo "管理域名"
admin_api() { # admin_api <http|https> <路径> [curl 参数…],通过 Kong 访问管理 API
  printf 'header = "Authorization: Bearer %s"\n' "$GATEWAY_ADMIN_KEY" |
    web "$1" "$ADMIN$2" -K - -w ' HTTP=%{http_code}' "${@:3}"
}
check "证书自动签发" "$(wait_for 60 "\"domain\":\"$ADMIN\",\"state\":\"ACTIVE\"" api GET /system/status)" "\"domain\":\"$ADMIN\",\"state\":\"ACTIVE\""
check "可以通过 HTTPS 调用 API" "$(wait_for 10 HTTP=200 admin_api https /api/v1/me)" '"name":"admin"'
check "没有密钥时拒绝访问" "$(web https "$ADMIN/api/v1/me" -o /dev/null -w '%{http_code}')" 401
check "用 HTTP 调用时报错,不跳转" "$(admin_api http /api/v1/me)" HTTP=426
check "可以打开 API 文档" "$(web https "$ADMIN/ui/api-docs")" '"openapi":"3'
check "没有前端时不转发首页" "$(web https "$ADMIN/")" "no Route matched"
check "只开放 /api/ 和 API 文档" "$(admin_api https /healthz)" HTTP=404
check "普通站点不能使用管理域名" "$(api POST /sites "{\"name\":\"x\",\"domains\":[\"$ADMIN\"],\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"web\"}]}")" HTTP=409
GATEWAY_ADMIN_ALLOW=203.0.113.1 docker compose up -d --no-deps --wait manager >/dev/null 2>&1
check "不在白名单里的 IP 被拒绝" "$(wait_for 30 HTTP=403 admin_api https /api/v1/me)" HTTP=403
check "白名单不影响网站" "$(web https "$GOOD")" "Welcome to nginx"

echo "单独部署的管理前端"
code() { web "$1" "$ADMIN$2" -o /dev/null -w '%{http_code} %{redirect_url}'; }
printf 'COMPOSE_PROFILES=web\nGATEWAY_WEB_URL=http://admin-web:8080\n' >> .env
rm -f stop
( while [[ ! -f stop ]]; do admin_api https /api/v1/me; sleep 0.2; done > api.log 2>&1 ) & requests=$!
if ! ./install.sh > install.log 2>&1; then touch stop; tail -60 install.log; exit 1; fi
sleep 15; touch stop; wait "$requests" # Kong 最多 10 秒更新解析
check "启用期间 API 请求没有发到前端" "to-web=$(grep -c admin-web api.log);" "to-web=0;"
check "首页转给前端" "$(wait_for 30 "admin-web $ADMIN/" web https "$ADMIN/")" "admin-web $ADMIN/"
# 前端的页面在根路径下,中文在 /zh-CN/。manager 的 /healthz 不对外,也由前端应答
for p in /sites /zh-CN/sites/1 '/assets/a.js?v=1' /index.html /other /healthz /ui/other; do
  check "$p 转给前端" "$(web https "$ADMIN$p")" "admin-web $ADMIN$p"
done
check "/api/ 仍由 manager 处理" "$(admin_api https /api/v1/me)" '"name":"admin"'
check "没有密钥时由 manager 拒绝,不转给前端" "$(web https "$ADMIN/api/v1/me" -o /dev/null -w '%{http_code}')" 401
check "/ui/docs 仍由 manager 处理" "$(code https /ui/docs)" "302 https://$ADMIN:18443/ui/swagger-ui/index.html"
check "/ui/api-docs 仍由 manager 处理" "$(web https "$ADMIN/ui/api-docs")" '"openapi":"3'
check "/ui/api-docs/swagger-config 仍由 manager 处理" "$(web https "$ADMIN/ui/api-docs/swagger-config")" '"url"'
check "/ui/swagger-ui/ 仍由 manager 处理" "$(web https "$ADMIN/ui/swagger-ui/index.html")" "Swagger UI"
# 没有这个 token 时 manager 返回 404。转给前端会是 200,被页面的路由抢先匹配会是 308
check "证书验证仍由 manager 处理,HTTP 也可以访问" "$(web http "$ADMIN/.well-known/acme-challenge/none" -o /dev/null -w '%{http_code}')" 404
check "用 HTTP 调用 API 时报错,不跳转" "$(admin_api http /api/v1/me)" HTTP=426
for p in / /sites /zh-CN/sites/1 /ui/docs /ui/api-docs /ui/swagger-ui/index.html; do
  check "用 HTTP 打开 $p 时跳转" "$(code http "$p")" "308 https://$ADMIN$p"
done
check "配置一致" "$(api GET /system/status)" '"inSync":true'
check "通过管理域名新建用户" "$(admin_api https /api/v1/users -H 'Content-Type: application/json' -d '{"name":"web-test","role":"USER"}')" HTTP=201
ip=$(api GET '/audit-logs?limit=1' | sed -n 's/.*"path":"\/api\/v1\/users".*"ip":"\([^"]*\)".*/\1/p')
case $ip in ''|172.30.1.10|172.30.1.11) r="ip=$ip" ;; *) r=client ;; esac
check "操作日志记录访客的 IP,不是 Kong 或前端的" "$r" client
check "只监听本机的端口可以打开前端" "$(curl -sS -m 10 http://127.0.0.1:18089/)" "admin-web 127.0.0.1/"
docker compose stop admin-web >/dev/null 2>&1
check "前端停止后,页面返回 5xx" "$(web https "$ADMIN/" -m 30 -o /dev/null -w '%{http_code};%{time_total}')" "50"
check "前端停止后,API 正常" "$(admin_api https /api/v1/me)" HTTP=200
check "前端停止后,网站正常" "$(web https "$GOOD")" "Welcome to nginx"
GATEWAY_ADMIN_ALLOW=203.0.113.1 docker compose up -d --wait manager admin-web >/dev/null 2>&1
check "白名单限制页面" "$(wait_for 30 '403 ' code https /)" "403 "
check "白名单限制其他路径的页面" "$(code https /zh-CN/sites)" "403 "
check "白名单限制 API" "$(admin_api https /api/v1/me)" HTTP=403
check "白名单限制 API 文档" "$(code https /ui/docs)" "403 "
sed -e 's/^COMPOSE_PROFILES=.*/COMPOSE_PROFILES=/' -e 's/^GATEWAY_WEB_URL=.*/GATEWAY_WEB_URL=/' .env > .env.new && mv .env.new .env
if ! ./install.sh > install.log 2>&1; then tail -60 install.log; exit 1; fi
check "回退后不再转发首页" "$(wait_for 30 'no Route matched' web https "$ADMIN/")" "no Route matched"
check "回退后不再转发其他页面" "$(web https "$ADMIN/zh-CN/sites")" "no Route matched"
docker compose rm --stop --force admin-web >/dev/null 2>&1
check "可以删除前端容器" "containers=$(docker ps -aq --filter "name=$PROJECT-admin-web");" "containers=;"

echo "manager 停机"
docker compose stop manager >/dev/null 2>&1
docker compose up -d --force-recreate --no-deps --wait kong >/dev/null 2>&1
check "重建 Kong 后 HTTPS 仍可访问" "$(wait_for 20 'Welcome to nginx' web https "$GOOD")" "Welcome to nginx"
check "证书不变" "$(cert_info)" "$second"

if (( FAILED )); then
  echo "有失败项。manager 日志:"
  docker compose logs --no-log-prefix --tail 40 manager
  exit 1
fi
echo "全部通过"
