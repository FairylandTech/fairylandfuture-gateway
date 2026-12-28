# smoke.sh、cert-test.sh 和 migrate-test.sh 共用。引入时的当前目录是部署目录,要有 .env。
set -a; . ./.env; set +a
API="http://127.0.0.1:${MANAGER_PORT:-8088}/api/v1"
FAILED=0

check() { # check <说明> <实际> <预期包含的内容>
  if [[ $2 == *"$3"* ]]; then echo "  [通过] $1"; else echo "  [失败] $1"; echo "         实际:${2:0:300}"; FAILED=1; fi
}
# 请求体以 @ 开头时,表示上传该 zip 文件
# 默认用管理员密钥,设置 API_KEY 时用指定的密钥
api() { # api <方法> <路径> [请求体],输出“状态码 响应”。密钥从标准输入传入,不出现在进程列表里
  local type=application/json; [[ ${3:-} == @* ]] && type=application/zip
  local args=(-sS -m 30 -X "$1" -H "Content-Type: $type" -w ' HTTP=%{http_code}' -K -)
  [[ -n ${3:-} ]] && args+=(--data-binary "$3")
  printf 'header = "Authorization: Bearer %s"\n' "${API_KEY:-$GATEWAY_ADMIN_KEY}" | curl "${args[@]}" "$API$2" 2>&1
}
id_of() { sed -n 's/.*"data":{"id":\([0-9]*\),.*/\1/p' <<<"$1"; }
