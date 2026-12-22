#!/usr/bin/env bash
# 在生产服务器上启动或更新网关,不需要源码。可以重复执行,不会覆盖已有的密钥和数据。
# 用法:./start.sh <数据根目录> [manager 版本]
#   数据根目录    必填,绝对路径。数据库、静态文件和 Kong 的配置都放在里面
#   manager 版本  latest 或 vX.Y.Z。会写入 .env,不填时沿用 .env 里的版本,默认是 latest
# 例如:./start.sh /srv/gateway v0.2.0
set -euo pipefail

cd "$(dirname "$0")"
. ./lib.sh
usage="用法:./start.sh <数据根目录> [manager 版本],例如 ./start.sh /srv/gateway v0.2.0"
[[ $# -ge 1 && $# -le 2 ]] || die "$usage"
data_dir=$(clean_path "$1") version=${2:-}
valid_data_dir "$data_dir" || die "数据根目录${DATA_DIR_RULE}。$usage"
[[ -z $version || $version =~ ^[A-Za-z0-9_][A-Za-z0-9._-]*$ ]] || die "manager 版本的格式不正确:$version"
require openssl

set_env() { # set_env <名称> <值>
  (
    umask 077
    awk -F= -v k="$1" -v v="$2" '$1 == k { if (!done) print k "=" v; done = 1; next } { print }
      END { if (!done) print k "=" v }' .env > .env.tmp
  )
  mv .env.tmp .env
  echo "已在 .env 中设置 $1"
}
set_if_empty() { [[ -n $(env_value "$1") ]] || set_env "$1" "$2"; }

# 换一个目录会连到空数据库,已有的网站都会失效,所以不能只靠参数切换
if [[ -f .env ]]; then
  current=$(env_value DATA_DIR)
  [[ -z $current || $(clean_path "$current") == "$data_dir" ]] ||
    die "现在的数据在 $current,与参数 $data_dir 不同。要搬迁数据时,先停止网关并移动目录,再修改 .env 里的 DATA_DIR"
  # 以前的版本默认使用 fairyland-gateway-net 网络。已安装的网关沿用它,已接入的后端容器不用改
  if docker network inspect fairyland-gateway-net >/dev/null 2>&1; then set_if_empty GATEWAY_NET fairyland-gateway-net; fi
else
  # 新生成的密码和主密钥与已有的数据库不匹配
  if docker run --rm --user 0 --entrypoint test -v "$data_dir:/data" "$KONG_IMAGE" -e /data/postgres/PG_VERSION; then
    die "$data_dir 里已有数据库,但这里没有 .env。请把原来的 .env 复制到 $PWD/.env 再运行"
  fi
  ( umask 077; cat .env.example > .env )
fi
set_if_empty DATA_DIR "$data_dir"
set_if_empty GATEWAY_ADMIN_KEY "$(openssl rand -hex 32)"
set_if_empty GATEWAY_MASTER_KEY "$(openssl rand -hex 32)"
set_if_empty DB_PASSWORD "$(openssl rand -hex 24)"
set_if_empty KONG_UID "$(docker run --rm --entrypoint id "$KONG_IMAGE" -u)"
set_if_empty KONG_GID "$(docker run --rm --entrypoint id "$KONG_IMAGE" -g)"

# 先下载,失败时正在运行的网关和 .env 里的版本都不变
[[ -n $version ]] || version=$(env_value MANAGER_VERSION)
version=${version:-latest}
MANAGER_VERSION=$version docker compose pull manager ||
  die "无法下载 manager 镜像的 $version 版本。请检查网络和版本号;镜像不公开时,先运行 docker login ghcr.io"
if web_enabled; then
  subnet=$(env_value CONTROL_SUBNET)
  [[ -n $(env_value WEB_IP) || ${subnet:-172.30.0.0/24} == 172.30.0.0/24 ]] ||
    die "修改过 CONTROL_SUBNET,启用管理前端时还要在 .env 里设置 WEB_IP:新网段里的一个 IP,不能在 CONTROL_IP_RANGE 里"
  docker compose pull admin-web ||
    die "无法下载管理前端的镜像。请检查网络和 .env 里的 WEB_IMAGE、WEB_VERSION;镜像不公开时,先运行 docker login"
fi
[[ $version == "$(env_value MANAGER_VERSION)" ]] || set_env MANAGER_VERSION "$version"

# 在容器里以 root 创建目录,当前用户不需要有数据目录的权限。
# Kong 启动时 kong.yml 必须存在:先放一份空配置,manager 启动后会按数据库重新下发。
# static 容器用另一个用户运行,所以 sites 要允许所有用户读取
docker run --rm --user 0 --entrypoint sh -v "$data_dir:/data" "$KONG_IMAGE" -ec '
  mkdir -p /data/kong /data/sites /data/postgres
  [ -s /data/kong/kong.yml ] || echo "_format_version: \"3.0\"" > /data/kong/kong.yml
  chown -R kong /data/kong && chgrp -R "$(id -g kong)" /data/kong && chmod 700 /data/kong && chmod 600 /data/kong/kong.yml
  chown kong /data/sites && chgrp "$(id -g kong)" /data/sites && chmod 755 /data/sites'

if ! docker compose up -d --wait --wait-timeout 300; then
  docker compose ps -a
  docker compose logs --tail 40
  die "启动失败,原因见上面的日志"
fi
docker compose exec -T static nginx -t </dev/null || die "nginx/default.conf 有错误"
docker compose exec -T static nginx -s reload </dev/null
docker compose ps
echo
echo "启动完成,数据在 ${data_dir}。管理员 API Key 在 .env 的 GATEWAY_ADMIN_KEY。"
echo "请把 .env 另外保存:丢失 GATEWAY_MASTER_KEY 后,数据库里的证书私钥无法解密。"
grep -q '^ACME_TERMS_AGREED=true' .env || echo "证书签发还没有启用:在 .env 中设置 ACME_TERMS_AGREED=true 后,再运行一次本脚本。"
