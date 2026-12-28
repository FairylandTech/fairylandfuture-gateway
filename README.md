# FairylandFuture Gateway

基于 Kong 和 Java 的自托管网关。通过 API 就能绑定域名,添加反向代理或发布静态网站,HTTPS 证书自动签发和续期。

每套网关独立部署在一台服务器上,只管理自己的域名和后端。多套之间没有统一入口,由 DNS 分流,一套出故障不影响其他。

> [!WARNING]
> 第一期和第二期功能已写完,自动化测试使用模拟的 Kong 和证书机构,还没有在真实环境完成验收。请先在测试服务器上运行
> `scripts/` 里的[检查脚本](docs/operations.md#检查),不要直接用于生产环境。

## 功能

- **大量域名**:一个站点可以绑定上千个域名,单独增加、移除或移动,不影响其他域名。
- **反向代理**:按域名和路径转发,支持 WebSocket 和多个后端地址,可以设置读超时。
- **静态网站**:上传 zip 立即发布,可以放在任意路径下,可以切换版本和回滚,支持单页应用。
- **自动 HTTPS**:通过 Let's Encrypt 为每个域名签发和续期证书,失败时自动重试。
- **访问控制**:IP 黑白名单、密钥鉴权、限流、跨域和请求大小限制。管理员可以设置全局默认值,站点和路径可以覆盖或禁用,修改前可以预览影响。
- **管理页面**:前后端分离,由单独部署的前端容器 `admin-web` 提供,正在开发。manager 只提供 API 和 Swagger 文档。
- **多用户**:每个人使用自己的 API Key,普通用户只能管理自己的站点,所有修改都有日志。
- **安全变更**:Kong 不接受新配置时自动回滚,已有网站不受影响。
- **便于接入**:错误有固定的错误码,站点可以记录外部系统的编号,重复提交不会重复创建。
- **可迁移**:一条命令备份,在新服务器恢复后不用重新签发证书。

后续计划见[路线图](#路线图)。

## 架构

```mermaid
flowchart LR
    visitor(["访客"])
    caller(["API 调用方"])

    subgraph gateway["网关(一台服务器)"]
        kong["Kong 3.9.5<br/>HTTPS、路由转发"]
        manager["manager(Java)<br/>API、证书、发布"]
        static["static(nginx)<br/>静态文件"]
        files[/"静态文件目录"/]
        pg[("Postgres 17")]
    end

    backend["你的后端"]
    le["Let's Encrypt"]
    visitor -->|" 80 / 443 "| kong
    kong ---->|" 反向代理 "| backend
    kong -->|" 静态网站 "| static
    static --> files
    caller -.->|" 管理 API "| manager
    manager -.->|" 下发配置 "| kong
    manager -.->|" 发布文件 "| files
    manager -.->|" 读写 "| pg
    manager -.->|" 申请证书 "| le
```

实线是访客流量,虚线是管理流量。图中省略了三条:Kong 启动时读取本地的 `kong.yml`;签发证书时,Kong 把验证请求转发给 manager;设置管理域名后,Kong 把 API 的请求转发给 manager,启用了单独的前端时,页面转给 `admin-web`。

| 组件          | 职责                                        | 停机时的影响                         |
|---------------|---------------------------------------------|--------------------------------------|
| Kong          | 接收全部流量:HTTPS、按域名和路径转发        | 网站不可访问                         |
| static(nginx) | 只读取静态文件,不对外开放端口               | 静态网站不可访问,反向代理正常        |
| manager(Java) | 管理 API、生成 Kong 配置、签发证书、发布文件 | 网站正常,不能做管理操作,续期暂停     |
| Postgres      | 保存站点、证书、用户等数据                  | 同 manager                           |
| admin-web     | 可选,单独部署的管理前端,默认不启动          | 管理页面打不开,API 和网站正常        |

Kong 运行和重启都不依赖 manager 和 Postgres。

容器分布在三个网络里,后端容器与 Postgres 没有共同的网络:

| 网络                     | 成员                  |
|--------------------------|-----------------------|
| `fairylandfuture-gateway-net`  | Kong、你的后端容器    |
| `fairyland-control-net`  | Kong、manager、static,以及可选的 admin-web |
| `fairyland-database-net` | manager、Postgres     |

## 快速开始

需要一台 Linux 服务器,装有 Docker(带 Compose 插件)、`openssl` 和 `curl`,并且 80、443 端口空闲。

```bash
git clone https://github.com/FairylandTech/fairylandfuture-gateway.git
cd fairylandfuture-gateway
./deploy/dev/install.sh
```

脚本会在 `deploy/dev` 里生成 `.env`(包括随机的密码和密钥),用当前代码构建 manager 镜像并启动全部容器。第一次构建需要几分钟。

> [!IMPORTANT]
> 请把 `deploy/dev/.env` 另外保存。丢失其中的 `GATEWAY_MASTER_KEY` 后,数据库里的证书私钥无法解密。

启动一个示例后端,再用 API 给它绑定域名:

```bash
docker run -d --name demo --network fairylandfuture-gateway-net nginx:stable

KEY=$(sed -n 's/^GATEWAY_ADMIN_KEY=//p' deploy/dev/.env)
API=http://127.0.0.1:8088/api/v1

curl -X POST $API/upstreams -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"name": "demo", "targets": ["demo:80"]}'

curl -X POST $API/sites -H "Authorization: Bearer $KEY" -H 'Content-Type: application/json' \
  -d '{"name": "示例", "domains": ["demo.example.com"],
       "rules": [{"path": "/", "type": "PROXY", "upstream": "demo"}]}'

curl -H 'Host: demo.example.com' http://127.0.0.1/
```

最后一条命令返回 nginx 的欢迎页,说明转发成功。换成自己的域名并解析到服务器后,按[证书](docs/operations.md#证书)一节启用自动
HTTPS。

### 部署方式

`deploy` 下每个目录是一种部署方式,各自有 `docker-compose.yml`、`.env` 和数据。详细说明见[部署方式](docs/operations.md#部署方式)。

| 目录           | 用途                                   | 启动                                   |
|----------------|----------------------------------------|----------------------------------------|
| `deploy/local` | 本机开发,manager 在 IDE 里运行         | `./deploy/local/start.sh`              |
| `deploy/dev`   | 测试服务器,manager 用本地代码构建      | `./deploy/dev/install.sh`              |
| `deploy/prod`  | 生产服务器,不需要源码,使用发布的镜像   | `./start.sh /srv/gateway v0.2.0`       |

生产服务器上只把 `deploy/prod` 目录复制过去,再指定数据目录(绝对路径)和版本。不填版本时沿用 `.env` 里的设置,默认是 `latest`。镜像不公开时,先运行 `docker login ghcr.io`。

测试服务器和生产服务器都可以用部署目录里的 `backup.sh` 和 `restore.sh` 备份、恢复和迁移,见[备份和迁移](docs/operations.md#备份和迁移)。

### 从旧版本升级

更新前要先备份,步骤见[更新](docs/operations.md#更新)。更新后不正常时,可以[退回旧版本](docs/operations.md#退回旧版本)。只支持从 0.2.3 更新,更早的版本要先更新到 0.2.3。

## 文档

- [API 使用说明](docs/api.md):站点、静态文件发布、访问控制、用户和权限、接口列表。运行后可以打开 Swagger 文档 `/ui/docs`
- [部署和运维](docs/operations.md):本机开发、测试服务器、生产环境、检查、日志、更新、证书、管理域名、管理前端、备份和迁移
- [Kong 插件注册与配置继承设计](docs/design/plugin-design.md):0.3.0 已按它实现,真实环境验收尚未完成
- [开发说明](docs/development.md):在本机运行、模块和分包、测试、主要文件的位置、发布镜像

## 工作原理

### 修改配置

数据库是唯一的数据来源。每次修改都生成一份完整的 Kong 配置,整份生效或整份不生效:

```mermaid
flowchart LR
    change(["调用 API"]) --> save["取得锁<br/>在事务里保存修改"]
    save --> push["生成完整配置<br/>提交给 Kong"]
    push -->|"已加载"| ok["更新 kong.yml<br/>提交事务"]
    push -->|"校验未通过"| bad["回滚,返回 422"]
    push -->|"没有响应"| down["回滚,返回 503"]
```

manager 启动时和每分钟都会比对 Kong 的配置与数据库,不一致时重新下发。超时但实际已生效、中途断电等情况由它恢复。

### 签发证书

每个域名一张证书,一个域名解析出错不会连累其他域名。

1. 绑定域名后先开放 HTTP,立即可以访问。
2. manager 在后台向 Let's Encrypt 申请(需要先[启用](docs/operations.md#证书)),Kong 把验证请求转发给 manager 应答。
3. 签发成功后启用 HTTPS,并把 HTTP 跳转到 HTTPS。

续期时间优先采用证书机构的建议(ARI),没有时在剩余三分之一有效期时续期。

### 发布静态文件

上传的 zip 检查后解压到新的版本目录,再把 `current` 链接切换过去。回滚就是指回旧版本,发布和回滚都不需要修改 Kong 或 nginx 的配置。

### 设计取舍

- **Kong 不连接数据库**:避免逐项修改时只生效一半,Postgres 停机时 Kong 也能重启。代价是每次修改都要重新加载整份配置。
- **不用 Kong 的 ACME 插件**:不连接数据库时,它需要另外部署 Redis 等存储,也难以通过 API 返回签发状态和失败原因。
- **静态文件由 nginx 提供**:Kong 没有这个功能。Kong 在路径前加上站点编号后转发,新增站点不用重载 nginx。
- **限流计数保存在 Kong 的内存里**:不需要另外部署 Redis。代价是重启 Kong 后计数清零。
- **管理页面前后端分离**:manager 不再自带页面,只提供 API 和 Swagger 文档。页面作为单独的前端容器部署,manager 构建时不需要 Node。
- **单独的前端只提供页面**:`/api/` 由 Kong 直接转给 manager,不经过前端容器,操作日志才能记录访客的 IP,前端停机也不影响 API。启用方法见[单独部署的管理前端](docs/operations.md#单独部署的管理前端)。
- **固定使用开源镜像 `kong:3.9.5`**:3.10 起没有开源版,不要换成企业版镜像 `kong/kong-gateway`。开源版以后可能停止维护,所以与 Kong
  有关的代码集中在 `infrastructure/adapter/kong`,需要更换时只重写这一部分。

## 安全

- **Kong 管理接口**:没有权限控制,所以只监听内部网络的地址,不映射到服务器。
- **管理 API**:默认只监听服务器本机。从公网访问要设置[管理域名](docs/operations.md#管理域名),只接受 HTTPS,可以限制来源 IP。
- **后端地址**:只能转发到管理员登记的后端,不能登记本机回环、云主机元数据和网关内部的地址。
- **证书私钥**:用 AES-256-GCM 加密后存入数据库。`kong.yml` 含明文私钥,只有运行 Kong 和 manager 的用户可读,不包含在备份里。
- **API Key**:完整内容只在创建时显示一次,数据库只保存哈希,可以设置过期时间或删除。
- **站点的访问密钥**:Kong 需要原文才能验证,所以加密后存入数据库,并且明文写入 `kong.yml`,保护方式与证书私钥相同。
- **API 文档页面**:Swagger UI 的内容安全策略(CSP)只允许运行自己的脚本,也不允许被其他网站嵌入。
- **上传的 zip**:拒绝 `..`、绝对路径和符号链接,以点开头的文件不对外提供。

后端应读取 `X-Real-IP` 获取访客 IP。`X-Forwarded-For` 的第一个值可以由访客伪造。

## 开发

manager 使用 Java 25、Spring Boot 4.2、MyBatis-Plus、acme4j 和 springdoc。开发需要 Java 25 和 Maven,运行测试不需要 Docker:

```bash
mvn test
```

在本机运行、模块和分包、测试的写法、主要文件的位置和发布镜像,见[开发说明](docs/development.md)。

## 路线图

| 阶段   | 内容                                                                              | 状态                 |
|--------|-----------------------------------------------------------------------------------|----------------------|
| 第一期 | 反向代理、静态网站、自动 HTTPS、多用户、操作日志、管理域名、备份和迁移            | 已写完,等待真实环境验收 |
| 第二期 | 网站的限流、IP 黑白名单和接口鉴权(使用 Kong 自带的插件)                         | 已写完,等待真实环境验收 |
| 0.3.0  | 插件配置继承:管理员设置全局默认插件,站点和路径可以覆盖或禁用。先迁移已有的限流、IP 黑白名单和接口鉴权,再开放 CORS 和请求大小限制。见[设计提案](docs/design/plugin-design.md) | 已写完,等待真实环境验收,管理页面在前端仓库 |
| 第三期 | DNS 验证、泛域名证书                                                              | 未开始               |

0.3.0 不转换 0.2.x 的访问控制(IP 黑白名单、访问密钥和限流),数据库里有这些设置时 manager 停止启动,网站继续使用原来的配置。见[升级到 0.3.0](docs/operations.md#升级到-030)。

导入已有证书也还没有实现。不打算做:多机集群、管理多套网关的中央平台、让调用方直接提交 Kong 配置。

## 许可证

Copyright 2026 FairylandTech

本项目使用 [Apache License 2.0](LICENSE)。运行时使用的 Kong、nginx、Postgres 等组件遵循各自的许可证。
