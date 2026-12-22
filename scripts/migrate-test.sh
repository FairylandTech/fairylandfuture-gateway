#!/usr/bin/env bash
# 演练迁移:在测试环境里建站、签发证书、备份,然后删除整个环境,在另一个目录里恢复。
# 不需要域名和公网,不影响正在运行的网关,结束后自动删除。不要和 cert-test.sh 同时运行。
# 用法:./scripts/migrate-test.sh [dev|prod]   用哪种方式部署,默认是 dev。prod 的镜像用当前代码构建,不使用发布的镜像
set -uo pipefail
cd "$(dirname "$0")/.." # 项目根目录
. ./scripts/lib/sandbox.sh
TARGET=${1:-dev}
[[ $# -le 1 && ( $TARGET == dev || $TARGET == prod ) ]] || { echo "用法:./scripts/migrate-test.sh [dev|prod]" >&2; exit 1; }
ROOT=$PWD
OLD=.migrate-test/old
NEW=.migrate-test/new

clean() { cd "$ROOT" && sandbox_remove "$NEW"; sandbox_remove "$OLD"; rm -rf .migrate-test; }
clean
trap clean EXIT

zip_of() { # zip_of <版本>,测试网页
  case $1 in
    1) echo UEsDBBQAAAAIAFEdkF3rwg1YEQAAAA8AAAAKAAAAaW5kZXguaHRtbCtITE9VKErNSU0sTtU15AIAUEsBAhQDFAAAAAgAUR2QXevCDVgRAAAADwAAAAoAAAAAAAAAAAAAAIABAAAAAGluZGV4Lmh0bWxQSwUGAAAAAAEAAQA4AAAAOQAAAAAA ;;
    2) echo UEsDBBQAAAAIAFEdkF0okSBzEQAAAA8AAAAKAAAAaW5kZXguaHRtbCtITE9VKErNSU0sTtU14gIAUEsBAhQDFAAAAAgAUR2QXSiRIHMRAAAADwAAAAoAAAAAAAAAAAAAAIABAAAAAGluZGV4Lmh0bWxQSwUGAAAAAAEAAQA4AAAAOQAAAAAA ;;
  esac
}
use_old_env() { # 使用旧服务器的 .env。deploy/prod 的数据目录换成新的
  sed "s#^DATA_DIR=.*#DATA_DIR=$PWD/data#" "$ROOT/.migrate-test/old.env" > .env
}
upload() { zip_of "$1" | base64 -d > page.zip && api POST "/sites/$SITE_ID/releases" @page.zip; }

echo "启动旧环境(deploy/$TARGET)……"
sandbox_create "$OLD"
sandbox_env "$OLD"
if ! sandbox_image > "$OLD/build.log" 2>&1; then tail -60 "$OLD/build.log"; exit 1; fi
cd "$OLD/deploy/$TARGET" || exit 1
if ! sandbox_start > install.log 2>&1; then tail -60 install.log; exit 1; fi
. "$ROOT/scripts/lib/api.sh"
start_backend || exit 1

api POST /upstreams "{\"name\":\"web\",\"targets\":[\"$BACKEND:80\"]}" >/dev/null
r=$(api POST /sites "{\"name\":\"migrate-test\",\"domains\":[\"$GOOD\"],\"rules\":[{\"path\":\"/\",\"type\":\"STATIC\",\"spaFallback\":true},{\"path\":\"/proxy/\",\"type\":\"PROXY\",\"upstream\":\"web\"}]}")
SITE_ID=$(id_of "$r"); check "添加站点" "$r" HTTP=201
check "发布版本 1" "$(upload 1)" HTTP=201
check "发布版本 2" "$(upload 2)" HTTP=201
check "切换回版本 1" "$(api POST "/sites/$SITE_ID/releases/1/activate")" HTTP=200
check "证书已签发" "$(wait_for 90 '"state":"ACTIVE"' api GET "/sites/$SITE_ID/certificates")" '"state":"ACTIVE"'
check "HTTPS 可以访问" "$(wait_for 10 'page release-1' web https "$GOOD")" "page release-1"
certificate=$(cert_info)

echo "备份"
( while [[ ! -f stop ]]; do web https "$GOOD" -o /dev/null -w '%{http_code}\n'; done > requests.log 2>&1 ) & requests=$!
out=$(./backup.sh 2>&1); backup=$(ls "$PWD"/backups/gateway-*.tar 2>/dev/null | tail -1)
touch stop; wait "$requests"
check "生成备份文件" "$out" "备份完成"
check "备份期间网站访问没有中断" "failed=$(grep -vc '^200$' requests.log);" "failed=0;"
check "备份后 API 恢复" "$(api GET /system/status)" HTTP=200
[[ -n $backup ]] || { echo "$out"; exit 1; }

cd "$ROOT" || exit 1
mv "$backup" .migrate-test/backup.tar
cp "$OLD/deploy/$TARGET/.env" .migrate-test/old.env
echo "删除旧环境,在新目录恢复"
sandbox_remove "$OLD"
check "旧环境已停止" "$(web https "$GOOD" -o /dev/null -w '%{http_code}')" 000
sandbox_create "$NEW"
cd "$NEW/deploy/$TARGET" || exit 1
check "没有 .env 时拒绝恢复" "$(./restore.sh "$ROOT"/.migrate-test/backup.tar 2>&1)" "没有 .env"
use_old_env
sed 's/^GATEWAY_MASTER_KEY=.*/GATEWAY_MASTER_KEY=0000000000000000000000000000000000000000000000000000000000000000/' .env > .env.new && mv .env.new .env
check "主密钥不匹配时拒绝恢复" "$(./restore.sh "$ROOT"/.migrate-test/backup.tar 2>&1)" "与备份不匹配"
use_old_env
head -c 20000 "$ROOT"/.migrate-test/backup.tar > "$ROOT"/.migrate-test/broken.tar
check "备份文件损坏时拒绝恢复" "$(./restore.sh "$ROOT"/.migrate-test/broken.tar 2>&1)" "错误:备份文件"
mkdir "$ROOT"/.migrate-test/newer && tar -C "$ROOT"/.migrate-test/newer -xf "$ROOT"/.migrate-test/backup.tar
sed 's/^schema_version=.*/schema_version=9999/' "$ROOT"/.migrate-test/newer/manifest > manifest.new && mv manifest.new "$ROOT"/.migrate-test/newer/manifest
tar -C "$ROOT"/.migrate-test/newer -cf "$ROOT"/.migrate-test/newer.tar manifest database.dump sites.tar.gz
check "备份来自更新的版本时拒绝恢复" "$(./restore.sh "$ROOT"/.migrate-test/newer.tar 2>&1)" "备份来自更新版本"
check "拒绝恢复时没有创建数据" "$([[ -e data ]] || echo none)" none
out=$(./restore.sh "$ROOT"/.migrate-test/backup.tar 2>&1); check "恢复" "$out" "恢复完成"
start_backend

check "静态网页恢复,仍是版本 1" "$(wait_for 20 'page release-1' web https "$GOOD")" "page release-1"
check "证书没有重新签发" "$(cert_info)" "$certificate"
check "反向代理恢复" "$(wait_for 60 '<center>nginx/' web https "$GOOD/proxy/x")" "<center>nginx/"
check "可以切换到版本 2" "$(api POST "/sites/$SITE_ID/releases/2/activate" >/dev/null; web https "$GOOD")" "page release-2"
check "已有数据时不会直接覆盖" "$(./restore.sh "$ROOT"/.migrate-test/backup.tar 2>&1)" "加上 --replace"
# 升级后 manager 无法启动、要退回旧版本时,也要能先备份再替换
docker compose stop manager >/dev/null 2>&1
check "manager 停止时,--replace 也先备份再替换" "$(./restore.sh "$ROOT"/.migrate-test/backup.tar --replace 2>&1; ls backups)" "gateway-"
check "替换后回到备份时的版本" "$(wait_for 20 'page release-1' web https "$GOOD")" "page release-1"

if (( FAILED )); then echo "有失败项"; echo "最近一次恢复的输出:"; echo "$out"; exit 1; fi
echo "全部通过"
