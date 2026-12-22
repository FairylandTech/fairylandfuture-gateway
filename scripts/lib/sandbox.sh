# cert-test.sh 和 migrate-test.sh 共用:在单独的目录里另起一套网关,使用自己的端口、网段和数据。
# 默认用 deploy/dev 部署,TARGET=prod 时用 deploy/prod。manager 用当前代码构建。
# 证书机构是 Let's Encrypt 官方的测试程序 Pebble。在项目根目录里引入。

TARGET=dev
PROJECT=gateway-cert-test
BACKEND=$PROJECT-backend
GOOD=cert-test.example # Pebble 会把它和下面的管理域名解析到 Kong
ADMIN=admin.cert-test.example

sandbox_create() { # sandbox_create <目录>,复制运行所需的文件。部署目录是 <目录>/deploy/$TARGET
  local to=$1/deploy/$TARGET module
  mkdir -p "$to"
  # 不复制本机安装的 .env、data 和 backups
  cp "deploy/$TARGET"/*.sh "deploy/$TARGET/docker-compose.yml" "deploy/$TARGET/.env.example" "$to/"
  cp -R "deploy/$TARGET/nginx" "$to/"
  cp scripts/pebble/docker-compose.pebble.yml scripts/pebble/pebble.json scripts/pebble/admin-web.conf "$to/"
  [[ $TARGET == dev ]] || return 0 # 生产服务器上没有源码,镜像由 sandbox_image 构建
  cp pom.xml lombok.config Dockerfile .dockerignore "$1/"
  for module in gateway-*; do # 全部 Maven 模块,不复制构建结果
    [[ -f $module/pom.xml ]] || continue
    mkdir -p "$1/$module"
    cp -R "$module/pom.xml" "$module/src" "$1/$module/"
  done
}

# 用当前代码构建 manager 的镜像,代替发布的镜像。只有 deploy/prod 需要,install.sh 会自己构建
sandbox_image() { [[ $TARGET == dev ]] || docker build -t gateway-manager:cert-test .; }

sandbox_start() { # 在部署目录里执行
  if [[ $TARGET == dev ]]; then ./install.sh; else ./start.sh "$PWD/data"; fi
}

sandbox_env() { # sandbox_env <目录>,其余设置由 install.sh 或 start.sh 生成
  cat > "$1/deploy/$TARGET/.env" <<ENV
COMPOSE_PROJECT_NAME=$PROJECT
COMPOSE_FILE=docker-compose.yml:docker-compose.pebble.yml
CONTAINER_PREFIX=$PROJECT
GATEWAY_NET=$PROJECT-net
CONTROL_NET=$PROJECT-control-net
DB_NET=$PROJECT-database-net
HTTP_PORT=18080
HTTPS_PORT=18443
MANAGER_PORT=18088
WEB_PORT=18089
CONTROL_SUBNET=172.30.1.0/24
CONTROL_IP_RANGE=172.30.1.128/25
KONG_ADMIN_IP=172.30.1.10
WEB_IP=172.30.1.11
ACME_TERMS_AGREED=true
GATEWAY_ADMIN_DOMAIN=$ADMIN
GATEWAY_ADMIN_ALLOW=0.0.0.0/0,::/0
ACME_DIRECTORY=acme://pebble/pebble:14000
ENV
}

sandbox_remove() { # sandbox_remove <目录>,停止容器并删除目录
  docker rm -f "$BACKEND" >/dev/null 2>&1
  [[ -d $1 ]] || return 0
  local target
  for target in dev prod; do # 上一次可能用的是另一种部署方式
    [[ -f $1/deploy/$target/.env ]] && (cd "$1/deploy/$target" && docker compose down -v >/dev/null 2>&1)
  done
  # data 属于 Kong 的用户,要在容器里删除
  docker run --rm --user 0 --entrypoint rm -v "$PWD/$1:/work" kong:3.9.5 \
    -rf /work/deploy/dev/data /work/deploy/prod/data >/dev/null 2>&1
  rm -rf "$1"
}

start_backend() { docker run -d --name "$BACKEND" --network "$PROJECT-net" nginx:stable >/dev/null; }

web() { # web <http|https> <域名和路径> [curl 参数…]
  local host=${2%%/*} path=/ port=18080
  [[ $2 == */* ]] && path=/${2#*/}
  [[ $1 == https ]] && port=18443
  curl -sS -k -m 10 --noproxy '*' --resolve "$host:$port:127.0.0.1" "${@:3}" "$1://$host:$port$path" 2>&1
}

cert_info() { # 输出 Kong 当前使用的证书的颁发者和序列号
  openssl s_client -connect 127.0.0.1:18443 -servername "$GOOD" </dev/null 2>/dev/null |
    openssl x509 -noout -issuer -serial 2>&1
}

wait_for() { # wait_for <秒数> <包含的内容> <命令…>,输出最后一次的结果
  local limit=$1 want=$2 start=$SECONDS out; shift 2
  while :; do
    out=$("$@")
    [[ $out == *"$want"* ]] && break
    (( SECONDS - start >= limit )) && break
    sleep 1
  done
  echo "$out"
}
