# 开发说明

manager 使用 Java 25、Spring Boot 4.2、MyBatis-Plus、acme4j 和 springdoc。

## 运行测试

需要 Java 25 和 Maven,不需要 Docker:需要数据库的测试使用内嵌的 Postgres,Kong 和证书机构是模拟的。

```bash
mvn test                                # 全部测试
mvn test -DexcludedGroups=integration   # 只运行不需要数据库的测试
```

## 在本机运行

在本机运行 `gateway-bootstrap` 模块的 `GatewayApplication` 时,先用 `./deploy/local/start.sh` 启动 Kong、静态文件服务和 Postgres(需要 Docker,端口等说明见[本机开发](operations.md#本机开发))。manager 的设置都写在项目根目录的 `.env` 里,不使用 Spring 的 profile。工作目录必须是项目根目录。没有 `.env` 时 `start.sh` 会生成:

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

以上命令都在项目根目录执行。

## 模块

代码按 DDD 分层,每层是一个 Maven 模块,模块里只有同名的包,包名都以 `com.fairylandfuture.gateway` 开头:

```
gateway-common          各层共用的枚举、异常、工具类和 trace id,不依赖其他模块
gateway-domain          领域模型、业务规则,以及仓储和外部系统的接口
gateway-application     用例编排和事务
gateway-infrastructure  MyBatis-Plus、Kong、ACME、文件、配置,以及建表用的 schema.sql
gateway-interfaces      REST 接口、权限检查、定时任务的入口
gateway-bootstrap       启动类 GatewayApplication 和 application.yml,打包成 manager.jar
```

模块的依赖方向是 `bootstrap → interfaces → application → domain → common` 和 `bootstrap → infrastructure → domain`。依赖的版本都写在根目录的 `pom.xml` 里。

## 测试的写法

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

## 分包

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
adapter       外部系统接口的实现:Kong、ACME、静态文件、变更锁
shared        私钥加密
config        配置项和 Spring 配置,并创建领域层需要配置的对象
```

### 依赖的约定

`domain` 只依赖 JDK 和 `common` 里的枚举、异常、工具类,只能被 `application` 和 `infrastructure` 引用。
`interfaces` 只依赖 `application`。`application` 不依赖 `infrastructure` 和 `interfaces`。大部分约定由模块的依赖保证,违反时不能编译。
`interfaces` 在编译时仍然能看到 `application` 带入的 `domain`,这一条由 `gateway-bootstrap` 里的 `ArchitectureTest` 检查。它还检查包之间没有循环依赖、不使用
`record`。

## 主要文件的位置

| 位置                                                                                | 内容                                                |
|-----------------------------------------------------------------------------------|-----------------------------------------------------|
| `deploy/local/`                                                                   | 本机开发:Kong、静态文件服务和 Postgres             |
| `deploy/dev/`                                                                     | 测试服务器:容器和网络,安装、备份和恢复的脚本      |
| `deploy/prod/`                                                                    | 没有源码的服务器用的配置,启动、备份和恢复的脚本    |
| `scripts/`                                                                        | 检查部署结果的脚本                                  |
| `scripts/lib/`                                                                    | 检查脚本共用的函数:调用 API、另起一套测试环境       |
| `scripts/pebble/`                                                                 | 测试环境的配置:测试证书机构 Pebble 和代替管理前端的 nginx |
| `.github/workflows/manager-image.yml`                                             | 构建和发布 manager 镜像                             |
| `deploy/{dev,prod}/` 的 `lib.sh`、`backup.sh`、`restore.sh`                        | 备份和恢复,两份内容相同。两种部署方式的不同之处写在 `lib.sh` 末尾 |
| `deploy/*/nginx/default.conf`                                                     | 静态文件服务的 nginx 配置,三份内容相同             |
| `gateway-application/…/application/publish/ConfigPublisher.java`                  | 所有修改的入口:加锁、保存、下发、提交               |
| `gateway-application/…/application/service/CertificateIssuer.java`                | 后台签发、续期和重试                                |
| `gateway-domain/…/domain/service/PluginResolver.java`                             | 计算每条规则最终生效的插件,发布、查询和预览共用     |
| `gateway-domain/…/domain/model/plugin/valueobject/PluginCatalog.java`             | 可以使用的插件及其校验,新增插件从这里开始           |
| `gateway-infrastructure/…/infrastructure/adapter/kong/KongConfigRenderer.java`    | 由业务数据生成 `kong.yml`                           |
| `gateway-infrastructure/…/infrastructure/adapter/acme/AcmeCertificateAuthority.java` | 与证书机构交互                                      |
| `gateway-infrastructure/…/infrastructure/persistence/`                            | 数据对象、Mapper 和仓储实现                         |
| `gateway-interfaces/…/interfaces/web/security/AccessInterceptor.java`             | 普通用户的权限。新增接口默认只有管理员能访问        |
| `gateway-infrastructure/src/main/resources/schema.sql`                            | 数据表,启动时自动执行。改表结构时在末尾添加可重复执行的语句,并把第一行的版本加 1 |
| `gateway-infrastructure/…/infrastructure/persistence/migration/`                  | 不适合每次启动都执行的修改,如重建约束、转换数据。每一步只执行一次,完成后记入 `gateway_migrations` |

`…` 代表 `src/main/java/com/fairylandfuture/gateway`。

## 发布镜像

GitHub Actions 构建 amd64 和 arm64 镜像,发布到 `ghcr.io/fairylandtech/fairylandfuture/fairylandfuture-gateway-manager`:

| 触发条件                             | 更新的标签                |
|--------------------------------------|---------------------------|
| 推送到 `main`,或向 `main` 提交 PR   | `latest`                  |
| 推送版本标签,如 `v0.2.0`、`v1.0.0-rc1` | 同名标签,同时更新 `latest` |

- PR 还没合并时也会更新 `latest`,所以正式使用时应指定版本号。来自 fork 的 PR 只构建,不发布。
- 构建镜像时不运行测试,提交前先在本地执行 `mvn test`。
