# 部署和运维

## 部署方式

`deploy` 下每个目录是一种部署方式,各自有 `docker-compose.yml`、`.env` 和数据,互不影响:

| 目录           | 用途                     | manager                | `.env` 和数据                                              |
|----------------|--------------------------|------------------------|------------------------------------------------------------|
| `deploy/local` | 本机开发                 | 在 IDE 里运行          | 项目根目录的 `.env`,数据在 `deploy/local/data` 和 Docker 卷 |
| `deploy/dev`   | 测试服务器,需要源码      | 用本地代码构建镜像     | 都在 `deploy/dev` 里                                       |
| `deploy/prod`  | 生产服务器,不需要源码    | 使用发布的镜像         | `.env` 在 `start.sh` 旁边,数据在参数指定的目录             |

- 三份 `nginx/default.conf` 内容相同。`deploy/dev` 和 `deploy/prod` 的服务设置也相同,修改时一起改。
- `docker compose` 命令要在部署目录里执行,例如 `cd deploy/dev && docker compose logs manager`。
- `deploy/dev` 和 `deploy/prod` 都支持[备份和迁移](#备份和迁移)。两边的 `lib.sh`、`backup.sh` 和 `restore.sh` 内容相同,修改时一起改。

## 本机开发

在本机运行 Kong、静态文件服务和 Postgres,manager 在 IDE 里运行。需要 Docker(带 Compose 插件)和 `openssl`:

```bash
./deploy/local/start.sh
```

- 项目根目录没有 `.env` 时,会生成一份供 manager 使用,包括随机的管理员密钥和主密钥。已有时不修改,要让 `KONG_CONFIG_FILE` 和 `SITES_DIR` 指向 `deploy/local/data`,内容见[开发说明](development.md#在本机运行)。
- 在 IDE 里运行 `gateway-bootstrap` 模块的 `GatewayApplication`,工作目录设为项目根目录。API 是 `http://127.0.0.1:8080/api/v1`。
- 网站的端口是 8000 和 8443,Kong 的管理接口是 8001,Postgres 是 5432,都只监听 127.0.0.1。端口被占用时,把 `deploy/local/.env.example` 复制为 `deploy/local/.env` 再修改。
- Kong 把证书验证和管理域名的请求转给本机的 8080 端口。后端可以登记为 `host.docker.internal:端口`,或者让后端容器加入 `fairylandfuture-gateway-local-net` 网络后用容器名登记。
- Postgres 的密码固定是 `gateway`,不要用在服务器上。清空数据库:在 `deploy/local` 里运行 `docker compose down -v`。

## 测试服务器

在服务器的源码目录里部署,manager 用当前代码构建镜像,适合验证还没有发布的改动。需要 Linux、Docker(带 Compose 插件)、`openssl` 和 `curl`。在项目目录里执行:

```bash
./deploy/dev/install.sh
```

它会在 `deploy/dev` 里生成 `.env`(包括随机的密码和密钥),构建 manager 镜像,然后启动全部容器。可以重复执行,不会覆盖已有的 `.env` 和数据。

- 每次运行都会重新构建 manager,第一次要下载 Maven 依赖,需要几分钟。构建失败时正在运行的网关不受影响。
- 数据在 `deploy/dev/data`,备份在 `deploy/dev/backups`。
- 80 或 443 被占用时,修改 `deploy/dev/.env` 里的 `HTTP_PORT` 和 `HTTPS_PORT`,再运行一次。
- 提示网段冲突(`Pool overlaps`)时,把 `.env` 里的 `CONTROL_SUBNET`、`CONTROL_IP_RANGE`、`KONG_ADMIN_IP` 三项一起改掉。启用了[单独部署的管理前端](#单独部署的管理前端)时,还要修改 `WEB_IP`。
- `.env` 里的 `GATEWAY_MASTER_KEY` 用来加密证书私钥,要另外备份,并与数据库备份分开保存。

## 生产环境

服务器上不需要源码,只要把 `deploy/prod` 目录复制过去,例如放到 `/opt/fairylandfuture-gateway`。需要 Linux、Docker(带 Compose 插件)和
`openssl`。

```bash
cd /opt/fairylandfuture-gateway
./start.sh /srv/gateway          # 使用 latest
./start.sh /srv/gateway v0.2.0   # 指定版本
```

- 第一个参数是数据的根目录,必须填写,而且是绝对路径。数据库、静态文件和 Kong 的配置分别在它的 `postgres`、`sites`、`kong` 子目录里。
- 路径和版本会写入 `start.sh` 旁边的 `.env`。更新版本或修改 `.env` 后,再运行一次同样的命令。
- 路径与 `.env` 里的 `DATA_DIR` 不同时会拒绝启动,避免误连到空数据库。
- `.env` 里有随机生成的密码和密钥,要另外备份。只有数据没有 `.env` 时不能启动。
- 镜像不公开时,先运行 `docker login ghcr.io`。
- 查看日志等操作在同一目录里执行,例如 `docker compose logs manager`。
- 用同一目录里的 `backup.sh` 和 `restore.sh` 备份和恢复,见[备份和迁移](#备份和迁移)。

已经用 `./deploy/dev/install.sh` 部署的网关改用这种方式时,把 `deploy/dev/.env` 复制到 `start.sh` 旁边,数据根目录填写 `deploy/dev/data`
的绝对路径,例如 `./start.sh /path/to/fairylandfuture-gateway/deploy/dev/data`。

## 检查

| 脚本                        | 检查内容                                                              |
|-----------------------------|-----------------------------------------------------------------------|
| `./scripts/smoke.sh`        | 在已部署的网关上临时添加并删除一个站点,检查 API、Kong、静态文件、访问控制和权限。默认检查 `deploy/dev`,检查 `start.sh` 部署的网关时加上它所在的目录,例如 `./scripts/smoke.sh /opt/fairylandfuture-gateway` |
| `./scripts/cert-test.sh`    | 证书签发、续期、管理域名和单独部署的管理前端(用一个简单的 nginx 代替)。使用测试证书机构 Pebble,不需要域名和公网    |
| `./scripts/migrate-test.sh` | 演练备份、删除、在新目录恢复。默认用 `deploy/dev`,加上 `prod` 时用 `deploy/prod`:`./scripts/migrate-test.sh prod` |

后两个用当前代码临时另起一套独立的网关,使用 18080、18443、18088 端口,不影响正在运行的网关,结束后自动删除。不要同时运行这两个。

## 日志

manager 的每行日志都带有 trace id(方括号里的 32 个字符),同一次请求或同一轮后台任务的 trace id 相同。没有时显示 `-`
,例如启动阶段。

API 的每个响应都在 `X-Trace-Id` 里返回它,可以用来查出这次请求的全部日志。在部署目录里执行:

```bash
docker compose logs --no-log-prefix manager kong | grep 4bac66ceb4fc4ad8919d96eb2930409b
```

- 通过管理域名访问时,它就是 Kong 的请求 id,Kong 访问日志的 `kong_request_id` 与它相同。
- 每个请求结束时记一行访问日志:方法、路径、状态码、用时、用户和 IP。健康检查不记录。
- 日志不包含密钥、证书私钥和查询参数。请求被拒绝时,原因里可能带有填写的内容,例如用户名或路径。

## 更新

用 `deploy/dev` 部署时:

```bash
./deploy/dev/backup.sh
git pull
./deploy/dev/install.sh
```

用 `start.sh` 部署时,先用新版本的 `deploy/prod` 覆盖服务器上的文件,保留 `.env` 和 `backups`,再备份和更新。覆盖文件不影响正在运行的网关:

```bash
cd /opt/fairylandfuture-gateway
./backup.sh
./start.sh /srv/gateway v0.3.0
```

只更新 manager 时网站访问不中断;Kong 的镜像或设置有变化时会短暂中断。

只支持从 0.2.3 更新。更早的版本要先更新到 0.2.3(提交 `9b057e4`),按那个版本的 `docs/operations.md` 操作,确认正常后再更新到新版本。`deploy/dev/install.sh` 发现项目根目录有 0.2.2 或更早版本的 `.env` 时会拒绝执行,不影响正在运行的网关。

### 退回旧版本

manager 启动时会自动添加缺少的表和字段,所以不能只换回旧版本,还要恢复更新前的备份。备份之后的修改会丢失。

用 `start.sh` 部署时:

1. 把 `.env` 里的 `MANAGER_VERSION` 改成更新前的版本,例如 `v0.2.3`。这时不要运行 `start.sh`,否则旧版本会连到新版本的数据库。
2. 运行 `./restore.sh backups/gateway-日期-时间.tar --replace`,使用更新前的备份。它先备份现有数据,再恢复数据,最后启动旧版本。新版本的 manager 无法启动时也可以这样退回。

用 `deploy/dev` 部署时,先把代码换回更新前的版本,再运行 `./deploy/dev/restore.sh 备份文件 --replace`。
0.2.3 的脚本要求 manager 能正常启动。退回 0.2.3 而 manager 无法启动时,先在 `deploy/dev` 里运行 `docker compose down`,把 `data` 移到别处,再运行 `restore.sh`,不加 `--replace`。

### 升级到 0.3.0

- **Kong 的服务和路由改名一次,限流计数清零一次。** 规则的服务名从按顺序的 `site-站点编号-序号` 改为按[规则编号](api.md#规则编号)的 `site-站点编号-r规则编号`,补斜杠的跳转服务和各域名的路由也一样。升级后 manager 会重新下发一次 Kong 配置,网站不中断。以后调整顺序、修改路径都不再改名。用 Kong 的服务名或路由名做监控、查日志的,要改用新的名称。
- **启动时修改 `site_rules` 的两个唯一约束**,改为提交时才检查,用于交换两条规则的顺序或路径。修改期间会锁住这张表、重建两个索引,规则很多时启动会慢一些。完成后记入新表 `gateway_migrations`,以后启动不再执行。修改失败时 manager 停止启动,数据库不变,Kong 继续使用原来的配置。迁移完成之前,manager 不接受管理 API 的请求,也不校准 Kong 的配置。
- **不支持带着 0.2.x 的访问控制升级。** 访问控制改为[插件设置](api.md#访问控制),保存在新表 `plugin_configs`。这个版本不转换原来的 IP 黑白名单、访问密钥和限流,也不再读取它们。数据库里有这些设置时 manager 停止启动,日志写明原因,数据不变,Kong 继续使用原来的配置,网站不受影响。换回 0.2.x 的镜像就能继续使用。没有设置过访问控制的网关可以直接升级。
- 确实要升级时,先在 0.2.x 里记下并清空全部站点的访问控制,升级后再用插件重新设置。**从清空到重新设置好,这些网站没有保护**,可以先停用后端,或者在服务器的防火墙上限制访问。
- **每次启动都检查插件设置。** 有不认识的插件、不允许的层级或无效的配置时停止启动,日志写明站点、规则和插件名,Kong 继续使用原来的配置。不会跳过有问题的设置,否则已经生效的访问控制会悄悄消失。
- **升级成功后,禁止只把 manager 降级到 0.2.x。** 旧版本不认识插件设置,启动后的第一次校准和之后每分钟的校准都会去掉线上的访问控制。需要退回时,用升级前的备份恢复数据库,再运行对应版本的 manager。恢复备份会丢失备份之后的修改。
- 旧的调用方仍然可以用 `ipAllow`、`ipDeny`、`requireKey` 和 `rateLimit`,含义变为站点或规则这一层的覆盖,见[旧的访问控制字段](api.md#旧的访问控制字段)。启用全局默认插件之前,先把依赖这些字段判断访问权限的调用方改为查询生效结果。
- 表结构版本升到 8。0.3.0 的备份不能在旧版本上恢复。
- 修改站点时,不传 `ruleId` 的调用方仍按路径对应原有的规则,不用修改。

升级前按[备份和迁移](#备份和迁移)备份。最好先在备份的副本上启动新版本,比较升级前后的路由、插件、鉴权和限流。上线后确认系统状态里 Kong 与数据库已同步,再开放修改。

## 证书

证书签发默认关闭。启用步骤:

1. 把域名解析到服务器,并让公网能访问 80 和 443 端口。签发时 Let's Encrypt 固定访问 80 端口。
2. 阅读 [Let's Encrypt 服务条款](https://letsencrypt.org/repository/),同意后在 `.env` 中设置 `ACME_TERMS_AGREED=true`
   ,再运行 `./deploy/dev/install.sh`。
3. 查看[状态](api.md#接口列表):`GET /api/v1/sites/{id}/certificates`。此时使用测试环境,浏览器会提示证书不受信任,这是正常的。
4. 状态变为 `ACTIVE` 后,设置 `ACME_DIRECTORY=acme://letsencrypt.org` 并运行 `./deploy/dev/install.sh`,所有证书会自动换成正式证书。15 分钟内申请过的域名,等满 15 分钟再换。

先用测试环境,是因为正式环境的失败次数和签发数量都有限制。

- 每个域名单独签发,一个域名失败不影响其他域名。
- 在 `.env` 的 `GATEWAY_PUBLIC_IPS` 里填写网关的公网 IP 后,域名解析到这些 IP 时才申请证书,避免消耗证书机构的失败次数。没有解析好的域名状态是 `PENDING`,`lastError` 写明实际的地址和期望的地址,每 5 分钟重新检查一次。只填写 IPv4 时不检查域名的 IPv6 解析。域名经过 CDN 时不要填写。
- 一次绑定大量域名时,全部签发完可能要几个小时:Let's Encrypt 限制每个账号 3 小时内最多 300 个新订单,同一个主域名每周最多 50 张新证书。超过后按它给出的时间自动重试。没有签发好的域名可以先用 HTTP 访问。限制可能会调整,以它的[文档](https://letsencrypt.org/docs/rate-limits/)为准。
- 域名移除后,有效的证书默认保留 7 天,用 `CERTIFICATE_RETENTION` 调整。期间同一用户重新绑定时直接使用。
- 每个域名一张证书,签发后 HTTP 自动跳转到 HTTPS。站点设置 `"forceHttps": false` 时不跳转。
- 优先按证书机构建议的时间续期,没有建议时在剩余三分之一有效期时续期。续期失败时旧证书继续使用。
- 签好证书时 Kong 没有响应,证书照常保存,不算失败,也不会重新签发。Kong 恢复后由每分钟一次的自动修复下发。Kong 明确拒绝的证书不保存,按失败处理。
- 磁盘已满或目录没有权限,写不了 `kong.yml` 时,签好的证书同样照常保存,日志里有“没能写入 kong.yml”。问题解决后由自动修复补写。在此之前,通过 API 的修改都会失败并回滚。
- Kong 接受之前,新证书替换掉的旧证书另外保留。Kong 恢复后才拒绝新证书时,manager 换回旧证书(第一次签发的域名则不再使用证书),按失败处理并稍后重新申请,其他修改照常下发,不需要人工处理。移除域名时保留的证书重新使用时也一样。
- 失败后依次等待 15 分钟、1 小时、6 小时、24 小时重试。证书签好但被 Kong 拒绝也算失败,Kong 接受证书后才重新计数。修好问题后可以调用 `retry` 立即重试,但距离这个域名上次尝试要超过 15 分钟。

| 状态      | 含义                                             |
|-----------|--------------------------------------------------|
| `PENDING` | 等待签发。`lastError` 有值时表示域名还没有解析到网关 |
| `ACTIVE`  | 证书有效。`lastError` 有值时表示最近一次续期失败 |
| `FAILED`  | 从未签发成功,原因在 `lastError`                  |
| `EXPIRED` | 证书已过期且续期没有成功                         |

## 管理页面

manager 不提供管理页面,只提供 API 和 Swagger 文档。管理页面由前后端分离的前端项目提供,作为[单独部署的管理前端](#单独部署的管理前端)运行,目前还在开发。

在此之前,可以在 Swagger 文档里填写 API Key 后直接调用接口:

- 没有设置管理域名时,先建立隧道,再打开 `http://127.0.0.1:8088/ui/docs`:

  ```text
  ssh -L 8088:127.0.0.1:8088 用户@服务器
  ```

- 设置了[管理域名](#管理域名)后,直接打开 `https://管理域名/ui/docs`。
- 建议为自己创建单独的密钥,不要使用 `.env` 里的内置管理员密钥。

## 管理域名

设置后,可以从公网用 `https://管理域名/api/v1/…` 调用 API,或打开 API 文档 `https://管理域名/ui/docs`。启用[单独部署的管理前端](#单独部署的管理前端)后,还可以打开 `https://管理域名/` 使用管理页面。

1. 准备一个专用的域名,解析到服务器。它不能同时用于站点。
2. 按[证书](#证书)一节启用证书签发,并使用**正式环境**。测试环境的证书不受信任,调用方如果忽略证书错误,密钥可能被截获。
3. 在 `.env` 中设置,再运行 `./deploy/dev/install.sh`:

   ```text
   GATEWAY_ADMIN_DOMAIN=gw.example.com
   GATEWAY_ADMIN_ALLOW=203.0.113.5,198.51.100.0/24
   ```

4. 在服务器上查看 `GET /api/v1/system/status` 的 `adminDomain`,证书状态变为 `ACTIVE` 后即可使用。

- 没有证书之前不开放。没有启用前端时只转发 `/api/` 和 API 文档,其他路径返回 404;启用后,其他路径都转给前端。用 HTTP 打开页面时跳转到 HTTPS;用 HTTP 调用 API 时返回 426,不会跳转。**如果误用了 HTTP,密钥已经明文发出,应立即更换。**
- `GATEWAY_ADMIN_ALLOW` 不填时不限制来源 IP。调用方 IP 固定时建议填写,不在名单里的 IP 会得到 403。白名单不影响网站和证书签发。
- 日常调用建议为每个人创建单独的密钥,不要共用 `.env` 里的内置管理员密钥。
- 签发失败后可以调用 `POST /api/v1/system/certificate/retry` 重试,距离上次尝试要超过 15 分钟。
- 配置格式有错,或者域名已被站点使用时,manager 会拒绝启动,原因在 `docker compose logs manager`。已有网站不受影响。

## 单独部署的管理前端

管理页面由独立的前端容器 `admin-web` 提供。默认不启用,此时管理域名只开放 API 和 API 文档。启用后,[管理域名](#管理域名)按路径转发:

| 路径                                           | 转给                                              |
|------------------------------------------------|---------------------------------------------------|
| `/api/`                                        | manager                                           |
| `/ui/docs`、`/ui/api-docs`、`/ui/swagger-ui/`  | manager,API 文档                                  |
| `/.well-known/acme-challenge/`                 | manager,证书验证                                  |
| 其他路径                                       | `GATEWAY_WEB_URL`。`GATEWAY_ADMIN_ALLOW` 同样有效 |

前端的页面在根路径下,例如 `https://管理域名/sites`,中文页面在 `https://管理域名/zh-CN/sites`。前端不能使用上表里转给 manager 的路径。

下面的 `.env` 指 `deploy/dev/.env`,`docker compose` 命令在 `deploy/dev` 里执行。用 `start.sh` 部署时,改为 `start.sh` 所在的目录,并把 `./deploy/dev/install.sh` 换成 `./start.sh 数据根目录`。

### 启用

1. 先设置好管理域名,证书状态是 `ACTIVE`。没有管理域名时,`GATEWAY_WEB_URL` 不起作用,只能通过隧道打开前端。
2. 在 `.env` 中设置:

   ```text
   COMPOSE_PROFILES=web
   GATEWAY_WEB_URL=http://admin-web:8080
   ```

3. 运行 `./deploy/dev/install.sh`。它会先下载前端的镜像,下载失败时不改动正在运行的网关。

- `GATEWAY_WEB_URL` 只能填写 `http://主机` 或 `http://主机:端口`。格式不正确时 manager 会拒绝启动,原因在 `docker compose logs manager`。已有网站不受影响。
- 镜像由 `WEB_IMAGE` 和 `WEB_VERSION` 指定,不填时使用 `ghcr.io/fairylandtech/fairylandfuture/fairylandfuture-gateway-ui` 和 `latest`。`start.sh` 的版本参数只表示 manager 的版本。
- 前端的 IP 是固定的,默认 `172.30.0.11`。修改过 `CONTROL_SUBNET` 时,要在 `WEB_IP` 里填写新网段里的一个 IP,不能在 `CONTROL_IP_RANGE` 里。
- 前端容器停止时,只有页面打不开,API 和网站不受影响。

### 更新

修改 `.env` 里的 `WEB_VERSION`(使用 `latest` 时不用改),再运行 `./deploy/dev/install.sh`。

### 通过 SSH 隧道打开

前端也监听服务器本机的 8089 端口(`WEB_PORT`)。在自己的电脑上建立隧道,再打开 `http://127.0.0.1:8089/`:

```text
ssh -L 8089:127.0.0.1:8089 用户@服务器
```

这样访问不经过 Kong,`/api/` 的请求也会发到前端容器。前端镜像自己把 `/api/` 转发给 `http://manager:8080` 时才能登录和操作,并且操作日志里的 IP 是前端容器的。镜像没有转发时只能看到页面,请改用管理域名。

### 回退

1. 清空 `.env` 里的 `GATEWAY_WEB_URL`,再运行 `./deploy/dev/install.sh`。管理域名只开放 API 和 API 文档。
2. 不再需要前端容器时,清空 `COMPOSE_PROFILES`,再停止并删除容器。只清空设置不会停止已经运行的容器:

   ```bash
   docker compose rm --stop --force admin-web
   ```

## 备份和迁移

`deploy/dev` 和 `deploy/prod` 的用法相同,都在部署目录里执行:`deploy/dev`,或者服务器上 `start.sh` 所在的目录。需要 `openssl`、`curl` 和 `tar`。

```text
./backup.sh            # 生成 backups/gateway-日期-时间.tar
./backup.sh --keep 7   # 同时只保留最近 7 份
```

- 包含数据库(站点、证书、账号)和静态文件。备份期间暂停 manager,管理 API 短暂不可用,网站访问不受影响。
- 不包含 `.env`。其中的 `GATEWAY_MASTER_KEY` 用来解密证书私钥,**没有它就不能恢复备份**。请把 `.env` 另外保存,不要和备份放在一起。
- 备份保存在部署目录的 `backups` 里,不在 `DATA_DIR` 里。空间不够时,可以把 `backups` 换成指向其他磁盘的符号链接。
- 备份默认保存在本机,应再复制到其他机器。先手动备份一次,再用 `crontab -e` 添加每天凌晨 3 点的自动备份,目录换成实际的部署目录:

  ```text
  0 3 * * * cd /opt/fairylandfuture-gateway && ./backup.sh --keep 7 >> backups/backup.log 2>&1
  ```

迁移到新服务器:

1. 旧服务器:运行 `./backup.sh`。之后不要再修改站点,否则新服务器上没有这些修改。
2. 把部署文件、备份文件和旧服务器的 `.env` 复制到新服务器。`deploy/dev` 需要全部代码,`deploy/prod` 只需要这个目录,`.env` 都放在部署目录里。需要时修改 `.env` 里的端口、网段和 `DATA_DIR`。
3. 新服务器:运行 `./restore.sh 备份文件`。不用先运行 `install.sh` 或 `start.sh`。
4. 让后端在新服务器上可用:后端容器加入 `fairylandfuture-gateway-net`;后端地址有变化时,用 `PUT /api/v1/upstreams/{id}` 修改。
5. 修改 DNS 之前,按 `restore.sh` 最后显示的命令检查每个域名。原有证书可以直接使用,不会重新签发。
6. 把 DNS 改到新服务器,确认访问正常后再停掉旧服务器。

- 当前网关已有数据时,`restore.sh` 会拒绝执行。加上 `--replace` 后,会先自动备份再替换。恢复中途失败时,原有数据不变。
- 不能用旧版本恢复新版本的备份。`deploy/prod` 按 `.env` 里 `MANAGER_VERSION` 的镜像判断,`deploy/dev` 按当前代码判断。
- 两种部署方式的备份可以互相恢复,例如在测试服务器上用生产环境的备份试用新版本。`GATEWAY_MASTER_KEY` 要与备份时相同,`ACME_TERMS_AGREED` 保持 `false`,避免重复申请证书。
