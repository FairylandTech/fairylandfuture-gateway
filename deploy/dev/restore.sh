#!/usr/bin/env bash
# 从备份恢复,也用于迁移到新服务器。
# 用法:./restore.sh <备份文件> [--replace]
#   --replace  当前网关已有数据时必须加上。会先自动备份现有数据,再用备份的内容替换
set -euo pipefail
cd "$(dirname "$0")" # 部署目录:deploy/dev,或生产服务器上 start.sh 所在的目录
. ./lib.sh

[[ $# -ge 1 && $# -le 2 && ${2:---replace} == --replace ]] || die "用法:$0 <备份文件> [--replace]"
file=$1 replace=${2:-}
[[ $file == /* ]] || file=$OLDPWD/$file # 相对于运行脚本时所在的目录
require openssl tar curl
[[ -f $file ]] || die "找不到备份文件 $file"
[[ -f .env ]] || die "没有 .env。请把原服务器的 .env 复制到 $PWD/.env,按需修改端口等设置后再运行"
use_data_dir

# ---------- 检查备份,此时还没有改动任何数据 ----------
umask 077
mkdir -p backups # 放在本目录里:备份可能很大,/tmp 不一定放得下
work=$(mktemp -d backups/.restore-XXXXXX)
stopped= preparing=
finish() {
  rm -rf "$work"
  if [[ -n $preparing ]]; then # 中途失败,清理准备了一半的内容。现有数据还没有改动
    in_sites "rm -rf .restoring" </dev/null || true
    sql postgres "drop database if exists gateway_restoring with (force)" || true
  fi
  if [[ -n $stopped ]]; then docker compose start manager >/dev/null 2>&1 || true; fi
}
trap finish EXIT
tar -C "$work" -xf "$file" manifest database.dump sites.tar.gz 2>/dev/null || die "备份文件不完整或格式不正确"
manifest() { sed -n "s/^$1=//p" "$work/manifest"; }
[[ $(manifest format) == 2 ]] || die "不支持的备份格式"
[[ $(manifest sha256_database) == "$(sha256 "$work/database.dump")" &&
   $(manifest sha256_sites) == "$(sha256 "$work/sites.tar.gz")" ]] || die "备份文件已损坏,校验值不一致"
[[ $(manifest master_key_fingerprint) == "$(key_fingerprint)" ]] ||
  die ".env 里的 GATEWAY_MASTER_KEY 与备份不匹配,证书私钥将无法解密。请使用备份时那台服务器的 .env"
schema=$(manifest schema_version) supported=$(restore_schema)
[[ $schema =~ ^[0-9]+$ ]] || die "备份里没有表结构版本"
(( schema <= supported )) || die "备份来自更新版本的网关(表结构版本 $schema,现在最高支持 $supported)。$UPDATE_HINT"
echo "备份时间:$(manifest created_at),$(manifest sites) 个站点"

make_data_dirs
docker compose up -d --wait postgres >/dev/null 2>&1 || die "Postgres 启动失败,请检查 docker compose logs postgres"
rows() { # rows <表名>,表不存在时输出 0
  if [[ $(sql gateway "select to_regclass('public.$1') is not null") == t ]]; then
    sql gateway "select count(*) from $1"
  else
    echo 0
  fi
}
existing=$(( $(rows sites) + $(rows upstreams) + $(rows api_keys) ))
if (( existing > 0 )); then
  [[ $replace == --replace ]] || die "当前网关已有站点、后端或用户密钥。确定要替换时加上 --replace,会先自动备份"
  echo "先备份现有数据……"
  ./backup.sh
fi
if (( existing == 0 )) && [[ -n $(in_sites "find . -mindepth 1 -maxdepth 1 -name '[0-9]*'" </dev/null) ]]; then
  die "数据库里没有站点,但 $DATA/sites 里有文件,无法自动备份。请先把 $DATA/sites 移到别处"
fi
# 从这里开始不再接受修改,否则会丢失
if manager_active; then
  stopped=1
  docker compose stop manager >/dev/null 2>&1
fi

# ---------- 恢复。先准备好全部内容,最后再替换 ----------
preparing=1
echo "准备静态文件……"
in_sites "rm -rf .restoring; mkdir .restoring; tar -xzf - -C .restoring" < "$work/sites.tar.gz"
echo "准备数据库……"
sql postgres "drop database if exists gateway_restoring with (force)"
sql postgres "create database gateway_restoring"
docker compose exec -T postgres pg_restore -U gateway -d gateway_restoring --no-owner --exit-on-error \
  < "$work/database.dump"

preparing=
echo "替换……"
sql postgres "drop database if exists gateway with (force)"
sql postgres "alter database gateway_restoring rename to gateway"
in_sites "find . -mindepth 1 -maxdepth 1 ! -name .restoring -exec rm -rf {} +
  find .restoring -mindepth 1 -maxdepth 1 -exec mv -t . {} +
  rmdir .restoring
  chown -R $(env_value KONG_UID):$(env_value KONG_GID) ."
# 本机的 Postgres 可能是用另一份 .env 初始化的,让密码与现在的 .env 一致
docker compose exec -T postgres psql -U gateway -d postgres -v ON_ERROR_STOP=1 -q \
  -v password="$(env_value DB_PASSWORD)" <<< "alter user gateway password :'password'"

echo "启动网关……"
stopped=
start_gateway > "$work/start.log" 2>&1 || { tail -60 "$work/start.log" >&2; die "数据已恢复,但网关启动失败"; }

port=$(env_value MANAGER_PORT)
in_sync() {
  printf 'header = "Authorization: Bearer %s"\n' "$(env_value GATEWAY_ADMIN_KEY)" |
    curl -sf -m 20 -K - "http://127.0.0.1:${port:-8088}/api/v1/system/status" | grep '"inSync":true' >/dev/null
}
for _ in {1..30}; do in_sync && break; sleep 2; done
in_sync || die "数据已恢复,但 Kong 的配置还不一致,请检查 docker compose logs manager kong"

echo
echo "恢复完成。域名:"
sql gateway "select '  ' || d.domain || case when c.expires_at is null then '(没有证书)'
  else '(证书 ' || to_char(c.expires_at, 'YYYY-MM-DD') || ' 到期)' end
  from site_domains d left join certificates c using (domain) order by d.domain"
https=$(env_value HTTPS_PORT)
echo
echo "修改 DNS 之前,可以在自己的电脑上这样检查,把地址换成这台服务器的 IP:"
echo "  curl -I --resolve 域名:${https:-443}:服务器IP https://域名:${https:-443}/"
