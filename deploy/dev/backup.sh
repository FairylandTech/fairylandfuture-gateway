#!/usr/bin/env bash
# 备份数据库和静态文件到部署目录的 backups/。备份期间暂停 manager,网站访问不受影响。
# 用法:./backup.sh [--keep 数量]    --keep 表示只保留最近几份,更早的会删除
#
# 备份里的证书私钥是加密的。解密用的主密钥在 .env 里,不包含在备份中,要另外保存。
set -euo pipefail
cd "$(dirname "$0")" # 部署目录:deploy/dev,或生产服务器上 start.sh 所在的目录
. ./lib.sh

keep=
if [[ $# -gt 0 ]]; then
  [[ $# -eq 2 && $1 == --keep && $2 =~ ^[1-9][0-9]*$ ]] || die "用法:$0 [--keep 数量]"
  keep=$2
fi
require openssl tar curl
[[ -f .env ]] || die "没有 .env,网关还没有安装"
use_data_dir
sql gateway "select 1" >/dev/null || die "无法读取数据库,请确认网关正在运行"
schema=$(backup_schema)

umask 077
name=gateway-$(date +%Y%m%d-%H%M%S)
work=backups/.$name
target=backups/$name.tar
mkdir -p "$work"
stopped=
finish() {
  rm -rf "$work" "$target.partial"
  if [[ -n $stopped ]]; then docker compose start manager >/dev/null 2>&1 || echo "manager 启动失败,请运行 docker compose start manager" >&2; fi
}
trap finish EXIT

# manager 本来就不正常时也能备份,例如升级后无法启动,要先备份再退回旧版本。这时备份后不等它恢复
healthy=
if wait_manager 0; then healthy=1; fi

# 暂停 manager,数据库和文件才能对应同一时刻
if manager_active; then
  stopped=1
  docker compose stop manager >/dev/null 2>&1
fi
echo "备份数据库……"
docker compose exec -T postgres pg_dump -U gateway -Fc gateway </dev/null > "$work/database.dump"
echo "备份静态文件……"
in_sites "tar --exclude=./.tmp --exclude=./.restoring -czf - ." </dev/null > "$work/sites.tar.gz"
sites=$(sql gateway "select count(*) from sites")
if [[ -n $stopped ]]; then docker compose start manager >/dev/null 2>&1 && stopped=; fi

cat > "$work/manifest" <<MANIFEST
format=2
created_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)
schema_version=$schema
sites=$sites
master_key_fingerprint=$(key_fingerprint)
sha256_database=$(sha256 "$work/database.dump")
sha256_sites=$(sha256 "$work/sites.tar.gz")
MANIFEST
tar -C "$work" -cf "$target.partial" manifest database.dump sites.tar.gz
mv "$target.partial" "$target"
if [[ -n $healthy ]]; then
  wait_manager 90 || die "备份已完成($target),但 manager 没有恢复运行,请检查 docker compose logs manager"
else
  echo "注意:manager 在备份前就没有正常运行,原因见 docker compose logs manager"
fi

echo "备份完成:$PWD/$target($(du -h "$target" | cut -f1),$sites 个站点)"
echo "恢复时还需要 .env 里的 GATEWAY_MASTER_KEY。请把 .env 另外保存,不要和备份放在一起。"

if [[ -n $keep ]]; then
  # 文件名带时间,按名称排序就是按时间排序
  ls backups | grep -E '^gateway-[0-9]{8}-[0-9]{6}\.tar$' | sort -r | tail -n +$((keep + 1)) |
    while read -r old; do rm -f "backups/$old"; echo "已删除旧备份:$old"; done
fi
