# install.sh、backup.sh 和 restore.sh 共用。在 deploy/dev 目录里引入:. ./lib.sh

die() { echo "错误:$*" >&2; exit 1; }

require() { # require <命令…>
  local c
  for c in docker "$@"; do command -v "$c" >/dev/null || die "缺少命令 $c"; done
  docker info >/dev/null 2>&1 || die "无法连接 Docker:确认它已启动,且当前用户有权限"
  docker compose version >/dev/null 2>&1 || die "缺少 Docker Compose 插件"
}

KONG_IMAGE=$(awk '$1 == "image:" && $2 ~ /^kong:/ { print $2; exit }' docker-compose.yml)
[[ -n $KONG_IMAGE ]] || die "docker-compose.yml 里没有找到 Kong 镜像"

env_value() { sed -n "s/^$1=//p" .env | tail -1; } # env_value <名称>,读取 .env 里的值

sha256() { openssl dgst -sha256 -r "$1" | cut -d' ' -f1; }

# 当前代码的表结构版本,写在 schema.sql 的第一行。写入备份,恢复时用来拒绝更新版本的备份
schema_version() {
  local version; version=$(sed -n '1s/^-- 表结构版本:\([0-9][0-9]*\)$/\1/p' ../../gateway-infrastructure/src/main/resources/schema.sql)
  [[ -n $version ]] || die "schema.sql 的第一行没有表结构版本"
  echo "$version"
}

# 主密钥的指纹。写入备份,恢复时用来确认 .env 与数据库匹配,不能由它推算出主密钥
key_fingerprint() {
  local key; key=$(env_value GATEWAY_MASTER_KEY)
  [[ -n $key ]] || die ".env 里没有 GATEWAY_MASTER_KEY"
  printf 'gateway-master-key:%s' "$key" | openssl dgst -sha256 -r | cut -c1-16
}

sql() { # sql <数据库> <语句>
  docker compose exec -T postgres psql -U gateway -d "$1" -v ON_ERROR_STOP=1 -Atqc "$2" </dev/null
}

# 在容器里以 root 操作 data/sites:这些文件属于 Kong 的用户,当前用户可能无权读写
in_sites() { # in_sites <shell 命令>,标准输入会传给命令
  docker run --rm -i --user 0 --entrypoint sh -v "$PWD/data/sites:/sites" "$KONG_IMAGE" -ec "cd /sites; $1"
}

# 不能用 grep -q:它找到后立即退出,会让 docker 写入失败,在 pipefail 下被当作“没有运行”
manager_running() { docker compose ps --status running --services | grep -x manager >/dev/null; }

# 是否启用了单独部署的管理前端(.env 的 COMPOSE_PROFILES)。不用 grep -q,原因同上
web_enabled() { docker compose config --services | grep -x admin-web >/dev/null; }

wait_manager() { # wait_manager <秒数>
  local url start=$SECONDS
  url="http://127.0.0.1:$(port=$(env_value MANAGER_PORT); echo "${port:-8088}")/healthz"
  until curl -sf -m 3 "$url" >/dev/null 2>&1; do
    (( SECONDS - start < $1 )) || return 1
    sleep 1
  done
}
