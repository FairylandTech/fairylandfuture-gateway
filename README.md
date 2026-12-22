# FairylandFuture Gateway

基于 Kong 和 Java 的自托管网关。通过 API 就能绑定域名,添加反向代理或发布静态网站,HTTPS 证书自动签发和续期。

每套网关独立部署在一台服务器上,只管理自己的域名和后端。多套之间没有统一入口,由 DNS 分流,一套出故障不影响其他。

> [!WARNING]
> 第一期和第二期功能已写完,自动化测试使用模拟的 Kong 和证书机构,还没有在真实环境完成验收。请先在测试服务器上运行
> `scripts/` 里的[检查脚本](docs/operations.md#检查),不要直接用于生产环境。已知缺陷见 [TODO.md](TODO.md)。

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
- **可迁移**:一条命令备份,在新服务器恢复后不用重新签发证书。目前只支持从源码目录安装的网关。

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
| `deploy/dev`   | 测试服务器,manager 用本地代码构建,支持备份和恢复 | `./deploy/dev/install.sh`      |
| `deploy/prod`  | 生产服务器,不需要源码,使用发布的镜像   | `./start.sh /srv/gateway v0.2.0`       |

生产服务器上只把 `deploy/prod` 目录复制过去,再指定数据目录(绝对路径)和版本。不填版本时沿用 `.env` 里的设置,默认是 `latest`。镜像不公开时,先运行 `docker login ghcr.io`。

### 从旧版本升级

先备份,再按[更新](docs/operations.md#更新)一节操作。只支持从 0.2.3 更新,更早的版本要先更新到 0.2.3。

## 文档

- [API 使用说明](docs/api.md):站点、静态文件发布、访问控制、用户和权限、接口列表。运行后可以打开 Swagger 文档 `/ui/docs`
- [部署和运维](docs/operations.md):本机开发、测试服务器、生产环境、检查、日志、更新、证书、管理域名、管理前端、备份和迁移
- [Kong 插件注册与配置继承设计](docs/design/plugin-design.md):0.3.0 已按它实现,真实环境验收尚未完成
- [TODO](TODO.md):已知缺陷和修复思路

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
  有关的代码集中在 `infrastructure/port/kong`,需要更换时只重写这一部分。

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

manager 使用 Java 25、Spring Boot 4.2、MyBatis-Plus、acme4j 和 springdoc。

开发需要 Java 25 和 Maven,不需要 Docker:需要数据库的测试使用内嵌的 Postgres,Kong 和证书机构是模拟的。

```bash
mvn test                                # 全部测试
mvn test -DexcludedGroups=integration   # 只运行不需要数据库的测试
```

在本机运行 `gateway-bootstrap` 模块的 `GatewayApplication` 时,先用 `./deploy/local/start.sh` 启动 Kong、静态文件服务和 Postgres。manager 的设置都写在项目根目录的 `.env` 里,不使用 Spring 的 profile。工作目录必须是项目根目录。没有 `.env` 时 `start.sh` 会生成:

```text
# 两个密钥用 openssl rand -hex 32 生成
GATEWAY_ADMIN_KEY=
GATEWAY_MASTER_KEY=
DB_URL=jdbc:postgresql://localhost:5432/gateway
DB_USER=gateway
DB_PASSWORD=gateway
KONG_ADMIN_URL=http://localhost:8001
KONG_CONFIG_FILE=deploy/local/data/kong/kong.yml
SITES_DIR=deploy/local/data/sites
```

值后面不能写注释。`SQL_INIT_MODE=never` 可以关闭启动时的自动建表。

在完整的环境里试用本地代码时,用 `./deploy/dev/install.sh`,它每次都会重新构建 manager。

以上命令都在项目根目录执行。代码按 DDD 分层,每层是一个 Maven 模块,模块里只有同名的包,包名都以 `com.fairylandfuture.gateway` 开头:

```
gateway-common          各层共用的枚举、异常、工具类和 trace id,不依赖其他模块
gateway-domain          领域模型、业务规则,以及仓储和外部系统的接口
gateway-application     用例编排和事务
gateway-infrastructure  MyBatis-Plus、Kong、ACME、文件、配置,以及建表用的 schema.sql
gateway-interfaces      REST 接口、权限检查、定时任务的入口
gateway-bootstrap       启动类 GatewayApplication 和 application.yml,打包成 manager.jar
```

模块的依赖方向是 `bootstrap → interfaces → application → domain → common` 和 `bootstrap → infrastructure → domain`。依赖的版本都写在根目录的 `pom.xml` 里。

每个模块只测试本模块的代码,测试的包名与被测的类相同:

```
gateway-domain          普通的单元测试
gateway-application     用例的测试。仓储和外部系统用 application/testkit 里的内存实现和替身代替,
                        由 GatewayFixture 装配,不启动 Spring,也不用数据库
gateway-infrastructure  仓储、表结构、迁移和 Kong、ACME、文件存储。需要数据库的测试继承 InfrastructureTest:
                        内嵌的 Postgres 加上只含基础设施层的 Spring 上下文,带 integration 标签
gateway-interfaces      控制器、鉴权、权限和错误响应。继承 WebLayerTest:MockMvc 加上用 Mockito 模拟的应用服务
gateway-bootstrap       只放要整个应用才能验证的测试(继承 IntegrationTest,带 integration 标签):
                        端到端的 GatewayApiTest、application.yml 里的设置,以及检查分层的 ArchitectureTest
```

一个行为跨几层时,每层各测自己的部分:请求怎样变成命令在接口层,用例的校验和流程在应用层,SQL 在基础设施层。
`application.yml` 在 `gateway-bootstrap`,其他模块的测试读不到它,用到的设置在各自的测试基类里给出。

各层按类别分包。`interfaces`:

```
rest
  controller  REST 接口
  payload     请求和响应的内容,按业务分子包,以及统一的返回格式 Response
web
  security    认证、权限检查和操作日志
  trace       trace id 和访问日志
  error       统一的错误响应
  openapi     Swagger 文档的公共部分。接口和字段的说明写在 controller 和 payload 的注解里
  shared      多个子包共用的部分:当前用户的属性名、Kong 添加的请求头、日志文本的处理
job           定时任务
```

`application`:

```
service     用例,以及证书签发和启动检查
publish     配置下发:所有影响 Kong 的修改在这里排队、保存和下发
contract    接口层只通过它们与应用层交换数据
  command   用例的输入
  result    用例的结果,按业务分子包
  shared    输入和结果都用到的类型:当前用户
port        由接口层实现的接口:操作日志的说明
```

`domain`:

```
model       聚合和实体,命名为 XxxDomain,按业务分子包。各业务的值对象在它的 valueobject 子包里
repository  仓储接口
service     领域服务:续期策略、版本保留策略、后端地址检查
port        外部系统的接口:证书机构、代理服务器、静态文件、变更锁、提交时才检查的约束
```

`infrastructure`:

```
persistence
  dataobject  数据对象,按业务分子包
  mapper      MyBatis-Plus 的 Mapper
  repository  仓储的实现
  migration   启动时执行一次的迁移,如修改约束
port          外部系统接口的实现:Kong、ACME、静态文件、变更锁
shared        私钥加密
config        配置项和 Spring 配置,并创建领域层需要配置的对象
```

`domain` 只依赖 JDK 和 `common` 里的枚举、异常、工具类,只能被 `application` 和 `infrastructure` 引用。
`interfaces` 只依赖 `application`。`application` 不依赖 `infrastructure` 和 `interfaces`。大部分约定由模块的依赖保证,违反时不能编译。
`interfaces` 在编译时仍然能看到 `application` 带入的 `domain`,这一条由 `gateway-bootstrap` 里的 `ArchitectureTest` 检查。它还检查包之间没有循环依赖、不使用
`record`。

| 位置                                                                                | 内容                                                |
|-----------------------------------------------------------------------------------|-----------------------------------------------------|
| `deploy/local/`                                                                   | 本机开发:Kong、静态文件服务和 Postgres             |
| `deploy/dev/`                                                                     | 测试服务器:容器和网络,安装、备份和恢复的脚本      |
| `deploy/prod/`                                                                    | 没有源码的服务器用的启动脚本和配置                  |
| `scripts/`                                                                        | 检查部署结果的脚本                                  |
| `.github/workflows/manager-image.yml`                                             | 构建和发布 manager 镜像                             |
| `deploy/*/nginx/default.conf`                                                     | 静态文件服务的 nginx 配置,三份内容相同             |
| `gateway-application/…/application/publish/ConfigPublisher.java`                  | 所有修改的入口:加锁、保存、下发、提交               |
| `gateway-application/…/application/service/CertificateIssuer.java`                | 后台签发、续期和重试                                |
| `gateway-domain/…/domain/service/PluginResolver.java`                             | 计算每条规则最终生效的插件,发布、查询和预览共用     |
| `gateway-domain/…/domain/model/plugin/valueobject/PluginCatalog.java`             | 可以使用的插件及其校验,新增插件从这里开始           |
| `gateway-infrastructure/…/infrastructure/port/kong/KongConfigRenderer.java`       | 由业务数据生成 `kong.yml`                           |
| `gateway-infrastructure/…/infrastructure/port/acme/AcmeCertificateAuthority.java` | 与证书机构交互                                      |
| `gateway-infrastructure/…/infrastructure/persistence/`                            | 数据对象、Mapper 和仓储实现                         |
| `gateway-interfaces/…/interfaces/web/security/AccessInterceptor.java`             | 普通用户的权限。新增接口默认只有管理员能访问        |
| `gateway-infrastructure/src/main/resources/schema.sql`                            | 数据表,启动时自动执行。改表结构时在末尾添加可重复执行的语句,并把第一行的版本加 1 |
| `gateway-infrastructure/…/infrastructure/persistence/migration/`                  | 不适合每次启动都执行的修改,如重建约束、转换数据。每一步只执行一次,完成后记入 `gateway_migrations` |

`…` 代表 `src/main/java/com/fairylandfuture/gateway`。

### 发布镜像

GitHub Actions 构建 amd64 和 arm64 镜像,发布到 `ghcr.io/fairylandtech/fairylandfuture/fairylandfuture-gateway-manager`:

| 触发条件                             | 更新的标签                |
|--------------------------------------|---------------------------|
| 推送到 `main`,或向 `main` 提交 PR   | `latest`                  |
| 推送版本标签,如 `v0.2.0`、`v1.0.0-rc1` | 同名标签,同时更新 `latest` |

- PR 还没合并时也会更新 `latest`,所以正式使用时应指定版本号。来自 fork 的 PR 只构建,不发布。
- 构建镜像时不运行测试,提交前先在本地执行 `mvn test`。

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
