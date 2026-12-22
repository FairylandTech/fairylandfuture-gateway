# 部署目录里的脚本共用。在部署目录里引入:. ./lib.sh
# deploy/dev 和 deploy/prod 的 lib.sh、backup.sh 和 restore.sh 内容相同,修改时两边一起改。
# 两种部署方式的不同之处都写在这个文件的末尾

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

# 主密钥的指纹。写入备份,恢复时用来确认 .env 与数据库匹配,不能由它推算出主密钥
key_fingerprint() {
  local key; key=$(env_value GATEWAY_MASTER_KEY)
  [[ -n $key ]] || die ".env 里没有 GATEWAY_MASTER_KEY"
  printf 'gateway-master-key:%s' "$key" | openssl dgst -sha256 -r | cut -c1-16
}

sql() { # sql <数据库> <语句>
  docker compose exec -T postgres psql -U gateway -d "$1" -v ON_ERROR_STOP=1 -Atqc "$2" </dev/null
}

# 在容器里以 root 操作数据目录:这些文件属于 Kong 和 Postgres 的用户,当前用户可能无权读写。先调用 use_data_dir
make_data_dirs() {
  mkdir -p "${DATA:?}" 2>/dev/null || true # 当前用户无权创建时,由 Docker 创建
  docker run --rm --user 0 --entrypoint sh -v "${DATA:?}:/data" "$KONG_IMAGE" -ec 'mkdir -p /data/sites /data/postgres'
}
in_sites() { # in_sites <shell 命令>,在 sites 目录里执行,标准输入会传给命令
  docker run --rm -i --user 0 --entrypoint sh -v "${DATA:?}/sites:/sites" "$KONG_IMAGE" -ec "cd /sites; $1"
}

# manager 是否在运行,包括启动失败后不断重启的情况。
# 不能用 grep -q:它找到后立即退出,会让 docker 写入失败,在 pipefail 下被当作“没有运行”
manager_active() { docker compose ps --status running --status restarting --services | grep -x manager >/dev/null; }

# 是否启用了单独部署的管理前端(.env 的 COMPOSE_PROFILES)。不用 grep -q,原因同上
web_enabled() { docker compose config --services | grep -x admin-web >/dev/null; }

wait_manager() { # wait_manager <秒数>,0 表示只检查一次
  local url start=$SECONDS
  url="http://127.0.0.1:$(port=$(env_value MANAGER_PORT); echo "${port:-8088}")/healthz"
  until curl -sf -m 3 "$url" >/dev/null 2>&1; do
    (( SECONDS - start < $1 )) || return 1
    sleep 1
  done
}

# ---------- 两种部署方式的不同之处 ----------
# use_data_dir      设置 DATA:数据的根目录,绝对路径
# backup_schema     现有数据的表结构版本,写入备份
# restore_schema    恢复后运行的 manager 支持的表结构版本,用来拒绝更新版本的备份
# start_gateway     安装或启动网关
# UPDATE_HINT       备份来自更新的版本时,提示怎样更新
if [[ -f start.sh ]]; then
  # deploy/prod:没有源码,数据在 .env 的 DATA_DIR,manager 使用发布的镜像
  UPDATE_HINT="请先把 .env 里的 MANAGER_VERSION 改成备份时使用的版本,或者更新的版本"
  DATA_DIR_RULE="要用绝对路径,只能包含字母、数字和 . _ - /,不能是根目录 /,也不能包含 . 或 .. 目录"

  # 合并连续的 /,去掉末尾的 /。HOME 以 / 结尾时,~/data 会展开成带 // 的路径
  clean_path() { local p; p=$(printf '%s' "$1" | tr -s /); printf '%s' "${p%/}"; }
  valid_data_dir() { [[ $1 =~ ^/[A-Za-z0-9._/-]+$ && ! $1 =~ (^|/)\.\.?(/|$) ]]; }

  use_data_dir() {
    DATA=$(clean_path "$(env_value DATA_DIR)")
    valid_data_dir "$DATA" || die ".env 里的 DATA_DIR 不正确:$DATA_DIR_RULE"
  }

  # Dockerfile 把 schema.sql 第一行的版本写入镜像的 /app/schema-version。0.2.x 的镜像没有这个文件,版本最高是 4。
  # 在容器里判断有没有这个文件,才不会把 Docker 的错误当作旧镜像
  image_schema() { # image_schema <镜像>
    local version
    version=$(docker run --rm --network none --entrypoint sh "$1" \
      -c 'if [ -e /app/schema-version ]; then cat /app/schema-version; else echo 4; fi' </dev/null) ||
      die "无法读取 manager 镜像 $1 的表结构版本"
    [[ $version =~ ^[0-9]+$ ]] || die "manager 镜像 $1 的表结构版本不正确:$version"
    echo "$version"
  }
  manager_image() { # .env 里指定的镜像
    docker compose config | awk '/^  [^ ]/ { s = ($1 == "manager:") } s && $1 == "image:" { print $2 }'
  }

  # 用现有容器的镜像,不看 .env:要退回旧版本时,.env 已经改成旧版本,而数据库是新版本的
  backup_schema() {
    local id image
    id=$(docker compose ps -aq manager) || die "无法查询 manager 容器"
    if [[ -n $id ]]; then
      image=$(docker inspect -f '{{.Image}}' "$id") || die "无法查询 manager 容器的镜像"
    else
      image=$(manager_image) || die "无法读取 docker-compose.yml"
    fi
    image_schema "$image"
  }
  restore_schema() {
    local image
    image=$(manager_image) || die "无法读取 docker-compose.yml"
    docker compose pull manager >&2 ||
      die "无法下载 ${image}。请检查网络和 .env 里的 MANAGER_VERSION;镜像不公开时,先运行 docker login ghcr.io"
    image_schema "$image"
  }

  start_gateway() { ./start.sh "${DATA:?}"; }
else
  # deploy/dev:数据在本目录的 data,manager 用本地代码构建
  UPDATE_HINT="请先更新本机的代码"

  use_data_dir() { DATA=$PWD/data; }

  # 当前代码的表结构版本,写在 schema.sql 的第一行
  source_schema() {
    local version; version=$(sed -n '1s/^-- 表结构版本:\([0-9][0-9]*\)$/\1/p' ../../gateway-infrastructure/src/main/resources/schema.sql)
    [[ -n $version ]] || die "schema.sql 的第一行没有表结构版本"
    echo "$version"
  }
  backup_schema() { source_schema; }
  restore_schema() { source_schema; }

  start_gateway() { ./install.sh; }
fi
