#!/usr/bin/env bash
# 在服务器上检查“调用 API → Kong 生效”的完整流程。会临时添加并删除 smoke-test.example 站点。
# 用法:./scripts/smoke.sh [部署目录]
#   部署目录  有 .env 和 docker-compose.yml 的目录,默认是 deploy/dev。用 start.sh 部署时,填写 start.sh 所在的目录
set -uo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd) # 项目根目录
DIR=${1:-$ROOT/deploy/dev}
cd "$DIR" 2>/dev/null || { echo "找不到目录 $DIR" >&2; exit 1; }
[[ -f .env ]] || { echo "$DIR 里没有 .env,请先运行 ./deploy/dev/install.sh" >&2; exit 1; }
. "$ROOT/scripts/lib/api.sh"

DOMAIN=smoke-test.example
BACKEND=gateway-smoke-backend
SITE_ID=; SITE_2=; UPSTREAM_ID=; USER_ID=
ZIP=$(mktemp)
# 两个版本的测试网页:index.html、assets/app.js,第一个版本还有一个不应该对外提供的 .env
ZIP_1=UEsDBBQAAAAIAG8ckF2KjIZ8EgAAABAAAAAKAAAAaW5kZXguaHRtbCvOzc9OVShKzUlNLE7VNeQCAFBLAwQUAAAACABvHJBdnKw3egcAAAAFAAAADQAAAGFzc2V0cy9hcHAuanPLKtY15AIAUEsDBBQAAAAIAG8ckF1ebMDmCQAAAAcAAAAEAAAALmVudgt2dQ5yDeECAFBLAQIUAxQAAAAIAG8ckF2KjIZ8EgAAABAAAAAKAAAAAAAAAAAAAACAAQAAAABpbmRleC5odG1sUEsBAhQDFAAAAAgAbxyQXZysN3oHAAAABQAAAA0AAAAAAAAAAAAAAIABOgAAAGFzc2V0cy9hcHAuanNQSwECFAMUAAAACABvHJBdXmzA5gkAAAAHAAAABAAAAAAAAAAAAAAAgAFsAAAALmVudlBLBQYAAAAAAwADAKUAAACXAAAAAAA=
ZIP_2=UEsDBBQAAAAIAG8ckF1J36tXEgAAABAAAAAKAAAAaW5kZXguaHRtbCvOzc9OVShKzUlNLE7VNeICAFBLAwQUAAAACABvHJBdX/8aUQcAAAAFAAAADQAAAGFzc2V0cy9hcHAuanPLKtY14gIAUEsBAhQDFAAAAAgAbxyQXUnfq1cSAAAAEAAAAAoAAAAAAAAAAAAAAIABAAAAAGluZGV4Lmh0bWxQSwECFAMUAAAACABvHJBdX/8aUQcAAAAFAAAADQAAAAAAAAAAAAAAgAE6AAAAYXNzZXRzL2FwcC5qc1BLBQYAAAAAAgACAHMAAABsAAAAAAA=

site() { curl -sS -m 10 -H "Host: $DOMAIN" "${@:2}" -w ' HTTP=%{http_code}' "http://127.0.0.1:${HTTP_PORT:-80}${1:-/}" 2>&1; }
wait_site() { # 等待最多 20 秒,直到响应包含指定内容
  local i body
  for i in {1..40}; do body=$(site); [[ $body == *"$1"* ]] && break; sleep 0.5; done
  echo "$body"
}
upload() { base64 -d <<<"$1" > "$ZIP" && api POST "/sites/$SITE_ID/releases" "@$ZIP"; }
cleanup() {
  rm -f "$ZIP"
  [[ -n $SITE_ID ]] && api DELETE "/sites/$SITE_ID" >/dev/null
  [[ -n $SITE_2 ]] && api DELETE "/sites/$SITE_2" >/dev/null
  [[ -n $UPSTREAM_ID ]] && api DELETE "/upstreams/$UPSTREAM_ID" >/dev/null
  [[ -n $USER_ID ]] && api DELETE "/users/$USER_ID" >/dev/null
  docker rm -f "$BACKEND" >/dev/null 2>&1
}
trap cleanup EXIT

docker rm -f "$BACKEND" >/dev/null 2>&1
docker run -d --name "$BACKEND" --network "${GATEWAY_NET:-fairylandfuture-gateway-net}" nginx:stable >/dev/null || exit 1

check "没有密钥时拒绝访问" "$(curl -sS -o /dev/null -w '%{http_code}' "$API/sites")" 401
check "Kong 可以连接" "$(api GET /system/status)" '"kongReachable":true'

r=$(api POST /upstreams "{\"name\":\"smoke-test\",\"targets\":[\"$BACKEND:80\"]}"); UPSTREAM_ID=$(id_of "$r")
check "登记后端" "$r" HTTP=201
r=$(api POST /sites "{\"name\":\"smoke-test\",\"domains\":[\"$DOMAIN\"],\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"smoke-test\"}]}"); SITE_ID=$(id_of "$r")
check "添加反向代理域名" "$r" HTTP=201
check "域名可以访问" "$(wait_site 'Welcome to nginx')" "Welcome to nginx"
check "重复的域名被拒绝" "$(api POST /sites "{\"name\":\"dup\",\"domains\":[\"$DOMAIN\"],\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"smoke-test\"}]}")" HTTP=409
check "配置一致" "$(api GET /system/status)" '"inSync":true'
check "总览有证书的数量" "$(api GET /overview)" '"certificates":{"active":'
check "全部站点的证书里有这个域名" "$(api GET "/certificates?q=$DOMAIN")" "\"domain\":\"$DOMAIN\""
check "搜索能找到这个站点" "$(api GET "/search?q=$DOMAIN")" "\"matchedDomain\":\"$DOMAIN\""

r=$(api POST /users '{"name":"smoke-test","role":"USER"}'); USER_ID=$(id_of "$r")
check "新建普通用户" "$r" HTTP=201
USER_KEY=$(api POST "/users/$USER_ID/api-keys" '{"name":"smoke-test"}' | sed -n 's/.*"key":"\([^"]*\)".*/\1/p')
check "新用户可以登录" "$(API_KEY=$USER_KEY api GET /me)" '"name":"smoke-test"'
check "看不到他人的站点" "$(API_KEY=$USER_KEY api GET "/sites/$SITE_ID")" HTTP=404
check "看不到他人的证书" "$(API_KEY=$USER_KEY api GET "/certificates?q=$DOMAIN")" '"data":[]'
check "搜索不到他人的站点" "$(API_KEY=$USER_KEY api GET "/search?q=$DOMAIN")" '"sites":{"items":[]'
check "不能执行管理员的操作" "$(API_KEY=$USER_KEY api DELETE "/upstreams/$UPSTREAM_ID")" HTTP=403
r=$(api DELETE "/users/$USER_ID"); check "删除用户" "$r" HTTP=204; [[ $r == *HTTP=204* ]] && USER_ID=
check "删除后密钥失效" "$(API_KEY=$USER_KEY api GET /me)" HTTP=401
check "操作日志有记录" "$(api GET '/audit-logs?limit=5')" '"detail":"用户 smoke-test"'

protect() { # protect <站点的附加字段> <规则的附加字段>
  api PUT "/sites/$SITE_ID" "{\"name\":\"smoke-test\",\"domains\":[\"$DOMAIN\"]$1,\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"smoke-test\"$2}]}"
}
check "设置 IP 白名单" "$(protect ',"ipAllow":["203.0.113.1"]' '')" HTTP=200
check "不在白名单里的 IP 被拒绝" "$(wait_site HTTP=403)" HTTP=403
check "设置密钥鉴权" "$(protect '' ',"requireKey":true')" HTTP=200
check "没有访问密钥时被拒绝" "$(wait_site HTTP=401)" HTTP=401
SITE_KEY=$(api POST "/sites/$SITE_ID/keys" '{"name":"smoke-test"}' | sed -n 's/.*"key":"\([^"]*\)".*/\1/p')
for _ in {1..40}; do r=$(site / -H "X-API-Key: $SITE_KEY"); [[ $r == *HTTP=200* ]] && break; sleep 0.5; done
check "带上访问密钥后可以访问" "$r" "Welcome to nginx"
r=$(api POST /sites "{\"name\":\"smoke-test-2\",\"domains\":[\"2.$DOMAIN\"],\"rules\":[{\"path\":\"/\",\"type\":\"PROXY\",\"upstream\":\"smoke-test\"}]}"); SITE_2=$(id_of "$r")
OTHER_KEY=$(api POST "/sites/$SITE_2/keys" '{"name":"smoke-test"}' | sed -n 's/.*"key":"\([^"]*\)".*/\1/p')
for _ in {1..40}; do r=$(site / -H "X-API-Key: $OTHER_KEY"); [[ $r == *HTTP=403* ]] && break; sleep 0.5; done
check "其他站点的访问密钥不能使用" "$r" HTTP=403
api DELETE "/sites/$SITE_2" >/dev/null; SITE_2=
check "设置限流" "$(protect '' ',"rateLimit":{"hour":3}')" HTTP=200
check "超过限流次数后被拒绝" "$(wait_site HTTP=429)" HTTP=429
check "取消访问控制" "$(protect '' '')" HTTP=200
check "取消后恢复访问" "$(wait_site 'Welcome to nginx')" "Welcome to nginx"
check "manager 不提供管理页面" "$(curl -sS -o /dev/null -w 'HTTP=%{http_code}' "http://127.0.0.1:${MANAGER_PORT:-8088}/" 2>&1)" HTTP=401
check "API 文档可以打开" "$(curl -sS "http://127.0.0.1:${MANAGER_PORT:-8088}/ui/api-docs" 2>&1)" '"openapi":"3'

docker compose up -d --force-recreate --no-deps --wait kong >/dev/null 2>&1
check "重建 Kong 后从 kong.yml 恢复" "$(wait_site 'Welcome to nginx')" "Welcome to nginx"

r=$(api PUT "/sites/$SITE_ID" "{\"name\":\"smoke-test\",\"domains\":[\"$DOMAIN\"],\"rules\":[{\"path\":\"/\",\"type\":\"STATIC\",\"spaFallback\":true},{\"path\":\"/proxy/\",\"type\":\"PROXY\",\"upstream\":\"smoke-test\"}]}")
check "改为静态站点" "$r" HTTP=200
check "上传 zip 并发布" "$(upload "$ZIP_1")" HTTP=201
check "网页可以访问" "$(wait_site 'smoke release-1')" "smoke release-1"
check "找不到路径时返回 index.html" "$(site /deep/link)" "smoke release-1"
check "assets 里的文件可以访问" "$(site /assets/app.js)" "js-1"
check "assets 缺失时返回 404" "$(site /assets/none.js)" HTTP=404
check "不提供 .env 等隐藏文件" "$(site /.env)" HTTP=404
check "发布新版本后立即生效" "$(upload "$ZIP_2" >/dev/null; site)" "smoke release-2"
check "回滚后立即生效" "$(api POST "/sites/$SITE_ID/releases/1/activate" >/dev/null; site)" "smoke release-1"

rules() { # rules <规则>,替换站点的全部规则
  api PUT "/sites/$SITE_ID" "{\"name\":\"smoke-test\",\"domains\":[\"$DOMAIN\"],\"rules\":[$1]}"
}
wait_path() { # wait_path <路径> <预期内容> [curl 参数…],等待最多 20 秒
  local i body
  for i in {1..40}; do body=$(site "$1" "${@:3}"); [[ $body == *"$2"* ]] && break; sleep 0.5; done
  echo "$body"
}
for path in /aaaa /aaaa/; do
  check "静态规则的路径改为 $path" "$(rules "{\"path\":\"$path\",\"type\":\"STATIC\"}")" HTTP=200
  check "$path:查找文件时去掉前缀" "$(wait_path /aaaa/assets/app.js js-1)" "js-1"
  check "$path:返回 index.html" "$(site /aaaa/)" "smoke release-1"
  check "$path:缺少末尾的 / 时跳转" "$(site '/aaaa?a=1&b=%2F' -o /dev/null -D -)" "ocation: /aaaa/?a=1&b=%2F"
  for p in /aaaax / /other /aaaa/none /aaaa/assets/; do check "$path:$p 返回 404" "$(site "$p")" HTTP=404; done
done
check "PROXY 规则的路径改为 /index" "$(rules '{"path":"/index","type":"PROXY","upstream":"smoke-test"},{"path":"/index.html","type":"PROXY","upstream":"smoke-test"}')" HTTP=200
check "匹配完整的路径" "$(wait_path /index.html 'Welcome to nginx')" "Welcome to nginx"
check "不匹配只有开头相同的路径" "$(site /index.htm)" "no Route matched"
check "增加域名" "$(api POST "/sites/$SITE_ID/domains" "{\"domains\":[\"2.$DOMAIN\",\"$DOMAIN\",\"bad_name\"]}")" '"status":"added"'
second() { curl -sS -m 10 -H "Host: 2.$DOMAIN" -w ' HTTP=%{http_code}' "http://127.0.0.1:${HTTP_PORT:-80}/index.html" 2>&1; }
for _ in {1..40}; do r=$(second); [[ $r == *HTTP=200* ]] && break; sleep 0.5; done
check "增加的域名可以访问" "$r" "Welcome to nginx"
check "移除域名" "$(api DELETE "/sites/$SITE_ID/domains/2.$DOMAIN")" HTTP=204
for _ in {1..40}; do r=$(second); [[ $r == *HTTP=404* ]] && break; sleep 0.5; done
check "移除的域名不能访问" "$r" HTTP=404
check "其他域名不受影响" "$(site /index.html)" "Welcome to nginx"

r=$(api DELETE "/sites/$SITE_ID"); check "删除站点" "$r" HTTP=204; [[ $r == *HTTP=204* ]] && SITE_ID=
check "删除后域名不再可用" "$(wait_site HTTP=404)" HTTP=404

if (( FAILED )); then echo "有失败项。日志:docker compose logs --tail 100 manager kong static"; exit 1; fi
echo "全部通过"
