# 提示词三:管理前端的实现

> **给谁用**:Claude Code、Codex 这类能读写仓库的编码 Agent。
>
> **怎么用**:
> 1. [提示词二](02-gateway-backend.md)(gateway 仓库的路由和新接口)已经执行完,改动在 gateway 仓库的 `feat/admin-ui-backend` 分支上。执行本提示词时,`../fairylandfuture-gateway` 要检出包含这些改动的分支。
> 2. 把第 11 节里的占位内容填好(设计稿、选定的主题变量,来自[提示词一](01-admin-ui-design.md)的产出)。
> 3. 在 `fairylandfuture-gateway-ui` 仓库里打开 Agent,并让它能读到同级目录的 gateway 仓库,把分隔线以下的内容整段粘贴。

---

请在本仓库(`FairylandTech/fairylandfuture-gateway-ui`,分支 `main`,目前只有 `AGENTS.md`、`CLAUDE.md` 和设计稿目录 `design/`,还没有工程代码)实现 **FairylandFuture Gateway 的管理前端**:一个 React 单页应用,打包成 Docker 镜像发布到 ghcr.io,作为 gateway 的 `admin-web` 容器与网关一起部署。

**有不明确的地方直接问我,不要猜测。** 本文没有写到、又会影响结构或行为的事情,先问再做。

## 1. 开始之前

gateway 仓库默认在同级目录 `../fairylandfuture-gateway`(远程是 `FairylandTech/fairylandfuture-gateway`)。读不到时先问我。**它对你是只读的**,不要修改里面的任何文件。

先阅读:

| 文件 | 看什么 |
|---|---|
| `../fairylandfuture-gateway/README.md` | 产品功能、架构、安全约定 |
| `../fairylandfuture-gateway/docs/api.md` | 全部接口、返回格式、错误码、权限、各种上限。**接口以它为准** |
| `../fairylandfuture-gateway/docs/operations.md` | “管理域名”“单独部署的管理前端”两节:前端怎么被接入和访问 |
| `../fairylandfuture-gateway/deploy/dev/docker-compose.yml` | `admin-web` 服务:端口、网络、镜像名、环境变量 |
| `../fairylandfuture-gateway/.github/workflows/manager-image.yml` | 镜像发布的触发条件和标签规则,前端与它保持一致 |
| `../fairylandfuture-gateway/Dockerfile` | Dockerfile 的写法和注释风格 |
| `../fairylandfuture-gateway/docs/plugin-design.md` | 插件继承的设计,后端已经实现。接口和行为以 `docs/api.md` 的“访问控制”为准 |
| `git -C ../fairylandfuture-gateway show 144f852^:gateway-manager/src/main/resources/static/ui/app.js` | 已删除的旧管理页面。新页面要覆盖它的全部功能,文案和校验可以参考 |

OpenAPI 文档在运行中的 manager 的 `/ui/api-docs`(JSON)。需要它来生成类型时,问我怎么取得,不要凭 `docs/api.md` 手写一份。

`docs/api.md` 的“总览”一节有两个为前端新增的接口:`GET /api/v1/overview`(站点、域名、后端和证书的数量)和 `GET /api/v1/certificates`(跨站点的证书列表)。它们和管理域名的新转发规则都在 gateway 仓库的 `feat/admin-ui-backend` 分支上。`docs/api.md` 里找不到这一节时,说明 `../fairylandfuture-gateway` 检出的分支不对,**先问我**,不要自己假设接口的路径和返回格式。

`docs/api.md` 的“搜索”一节是全局搜索用的 `GET /api/v1/search`,按关键字同时搜索站点、后端和用户。它在 `feat/admin-ui-search` 分支上,这个分支也包含上面两个接口。

**站点列表没有分页和搜索参数。** 站点列表的筛选在前端完成;全局搜索用 `GET /api/v1/search`。见第 10 节。

## 2. 已经确定的事项

| 事项 | 决定 |
|---|---|
| 框架 | React |
| UI 组件库 | Ant Design |
| 语言 | 英文和简体中文。默认英文 |
| 地址 | 英文在根路径,中文加 `/zh-CN` 前缀。例如 `/sites` 和 `/zh-CN/sites` |
| 主题 | 亮色和暗色,默认跟随系统,可以手动切换 |
| 登录 | 只用 API Key。默认只在当前标签页有效,可以勾选“记住我” |
| 功能范围 | 现有的全部管理 API,加上总览仪表盘、全局搜索(命令面板)、插件管理 |
| 测试 | 单元测试、组件测试、端到端测试 |
| 部署 | Docker 镜像,作为 gateway 的 `admin-web` 容器运行 |
| 镜像 | `ghcr.io/fairylandtech/fairylandfuture/fairylandfuture-gateway-ui` |
| 发布 | GitHub Actions,触发条件和标签规则与 manager 镜像相同 |

## 3. 技术栈

| 用途 | 选择 |
|---|---|
| 语言 | TypeScript,开启 `strict` |
| 构建 | Vite |
| 路由 | React Router |
| 服务端数据 | TanStack Query。所有来自接口的数据都由它管理 |
| 客户端状态 | 只有会话、主题、语言这类少量全局状态,用 Zustand 或 React Context,不引入更重的方案 |
| 国际化 | react-i18next |
| 表单 | Ant Design 的 Form |
| 请求 | 基于 `fetch` 的薄封装。上传需要进度,这一处用 `XMLHttpRequest` |
| 接口类型 | 由 OpenAPI 文档生成,不手改生成的文件 |
| 单元和组件测试 | Vitest、Testing Library、MSW |
| 端到端测试 | Playwright |
| 代码检查 | ESLint(含 TypeScript、React Hooks、无障碍、分层边界的规则)、Prettier |
| 包管理 | pnpm,通过 corepack 固定版本 |
| 运行环境 | 当前的 Node LTS,写进 `.nvmrc` 和 `package.json` 的 `engines` |

- 所有依赖使用实施时的最新稳定版。用法以官方文档为准,不要凭记忆写,尤其是 Ant Design 和 React Router 的大版本差异。
- 运行时依赖尽量少。上表以外要新增运行时依赖时,先说明理由。
- 不引入第二套组件库,不引入 Tailwind。自定义样式用 CSS Modules,颜色、间距、圆角一律取自 Ant Design 的主题变量,不写死色值。

## 4. 目录结构和分层

```text
fairylandfuture-gateway-ui/
├── .github/workflows/        发布镜像的工作流
├── deploy/nginx/             镜像里的 nginx 配置模板
├── e2e/                      端到端测试
├── scripts/                  镜像冒烟检查等脚本
├── public/
├── src/
│   ├── app/                  装配:入口、Provider、路由表、路由守卫、整体布局、全局错误边界
│   ├── pages/                路由对应的页面。只负责组合,不写业务逻辑,不直接发请求
│   ├── features/             业务模块,一个业务一个目录
│   │   ├── auth/             登录、会话、当前用户、权限判断
│   │   ├── dashboard/        总览
│   │   ├── sites/            站点、域名、规则、访问控制
│   │   ├── certificates/     证书
│   │   ├── releases/         发布版本
│   │   ├── site-keys/        站点的访问密钥
│   │   ├── upstreams/        后端
│   │   ├── api-keys/         API Key
│   │   ├── users/            用户
│   │   ├── audit-logs/       操作日志
│   │   ├── system/           系统状态
│   │   ├── plugins/          插件:全局默认值、站点和规则的插件、预览
│   │   └── command-palette/  全局搜索
│   └── shared/               与业务无关、可以复用的部分
│       ├── api/              请求封装、错误类型、OpenAPI 生成的类型
│       ├── ui/               通用组件:页头、状态标签、复制按钮、确认操作、空状态、出错状态等
│       ├── hooks/
│       ├── lib/              纯函数:时间和字节的格式化、域名和网段的校验等
│       ├── i18n/             初始化、语言与地址的转换
│       ├── theme/            主题变量、亮暗切换
│       └── config/           常量、路由路径、环境变量
├── Dockerfile
└── …
```

每个业务模块内部:

```text
features/sites/
├── api/          请求函数,以及查询 key 和 TanStack Query 的 hooks
├── model/        类型和纯函数:校验、转换、由数据推导出的状态。不依赖 React
├── components/   这个业务的组件
├── locales/      en.json、zh-CN.json
└── index.ts      对外公开的内容。模块外只能从这里引用
```

**依赖方向只能自上而下:`app → pages → features → shared`。**

- `shared` 不能引用 `features`、`pages`、`app`。
- 一个业务模块引用另一个时,只能引用对方的 `index.ts`,并且不能互相引用成环。
- 模块内部:`components` 可以用 `api` 和 `model`;`api` 可以用 `model`;`model` 只依赖 `shared/lib`。
- 组件不直接调用请求封装,只通过本模块 `api` 里的 hooks。
- OpenAPI 生成的类型只在 `api` 层使用,向上提供 `model` 里定义的类型。

这些约定用 ESLint 规则检查,违反时 CI 失败。它相当于 gateway 仓库的 `ArchitectureTest`。

## 5. 命名规范

| 对象 | 规则 | 例子 |
|---|---|---|
| 包名 | kebab-case | `fairylandfuture-gateway-ui` |
| 目录 | kebab-case。业务模块用复数名词 | `features/audit-logs/` |
| 文件 | kebab-case,用后缀表明内容 | `site-form.tsx`、`site-api.ts`、`site-queries.ts`、`use-debounced-value.ts`、`site-form.module.css` |
| 测试文件 | 与被测文件同目录,加 `.test`。端到端测试在 `e2e/` 下,加 `.spec` | `site-rules.test.ts`、`e2e/login.spec.ts` |
| 组件 | PascalCase 的名词。一个文件一个对外组件,文件名是组件名的 kebab-case | `SiteForm` 在 `site-form.tsx` |
| 组件的 props 类型 | 组件名加 `Props` | `SiteFormProps` |
| Hook | `use` 开头。查询用 `useXxxQuery`,修改用 `useXxxMutation` | `useSitesQuery`、`useCreateSiteMutation` |
| 请求函数 | 动词加资源:`list`、`get`、`create`、`update`、`delete`,或接口本身的动作 | `listSites`、`activateRelease`、`retryCertificate` |
| 其他函数 | camelCase,动词开头。返回布尔值的用 `is`、`has`、`can` 开头 | `formatBytes`、`isValidCidr` |
| 事件 | props 用 `onXxx`,处理函数用 `handleXxx` | `onSubmit`、`handleSubmit` |
| 变量 | camelCase。布尔值用 `is`、`has`、`can`、`should` 开头,集合用复数 | `isLoading`、`selectedDomains` |
| 常量 | 模块级的不可变值用 UPPER_SNAKE_CASE | `MAX_DOMAINS_PER_REQUEST` |
| 类型和接口 | PascalCase,不加 `I`、`T` 前缀 | `Site`、`CertificateState` |
| 路由路径 | kebab-case,资源用复数 | `/audit-logs` |
| 翻译的 key | 命名空间是模块名,key 用 camelCase 分层 | `sites:form.nameLabel` |
| CSS Modules 的类名 | camelCase | `styles.ruleList` |
| 环境变量 | 构建时用 `VITE_` 开头,容器里的用 UPPER_SNAKE_CASE | `VITE_DEV_API_TARGET`、`MANAGER_URL` |

- 不用缩写,`id`、`url`、`ip`、`api` 这类通用的除外。
- 只用具名导出,不用默认导出(路由懒加载确实需要时除外)。
- 除了业务模块的 `index.ts`,不写只做转发的 `index.ts`。
- 界面文案不写在组件里,全部放进语言文件,用 ESLint 规则检查。
- 注释用中文,只在需要解释“为什么”的地方写。

## 6. 路由和语言

### 路由

下表是英文的地址,中文在前面加 `/zh-CN`。

| 路径 | 页面 | 谁能访问 |
|---|---|---|
| `/login` | 登录 | 所有人 |
| `/` | 总览 | 登录后 |
| `/sites` | 站点列表 | 登录后 |
| `/sites/new` | 新建站点 | 登录后 |
| `/sites/:siteId` | 站点详情:概览 | 登录后。普通用户访问别人的站点时,后端返回 404,按“不存在”显示 |
| `/sites/:siteId/domains` | 域名与证书 | 同上 |
| `/sites/:siteId/rules` | 规则与访问控制 | 同上 |
| `/sites/:siteId/releases` | 发布版本 | 同上 |
| `/sites/:siteId/keys` | 访问密钥 | 同上 |
| `/sites/:siteId/settings` | 设置 | 同上 |
| `/upstreams` | 后端 | 登录后。普通用户只读 |
| `/api-keys` | 我的 API Key | 登录后 |
| `/users`、`/users/:userId` | 用户 | 管理员 |
| `/audit-logs` | 操作日志 | 管理员 |
| `/system` | 系统状态 | 管理员 |
| `/plugins` | 插件的全局默认值 | 管理员 |
| 其他 | 404 页面 | |

- 用浏览器历史记录的路由,不用 `#`。页面按路由懒加载。
- **这些前缀不能用作页面的路径**,它们在管理域名上转给 manager,或者是静态资源:`/api/`、`/ui/`、`/.well-known/`、`/assets/`、`/healthz`。
- 没有登录时跳到登录页,登录后回到原来的地址。回跳的地址只接受站内的相对路径。
- 普通用户看不到管理员的导航项。直接输入地址时显示“没有权限”的页面,不发请求。
- 筛选条件、搜索词、当前标签页都体现在地址里,刷新和分享链接后状态不丢。

### 语言

- 支持 `en`(默认,地址不带前缀)和 `zh-CN`(地址带 `/zh-CN` 前缀)。**地址是语言的唯一依据**,不根据浏览器语言自动跳转。
- 路由表只定义一次,挂在可选的语言段下面。生成链接和跳转统一通过 `shared/i18n` 提供的方法,业务代码不手写语言前缀。
- 切换语言就是替换地址的语言前缀,路径、查询参数和页面状态保持不变。
- 语言切换时一起切换:`<html lang>`、Ant Design 的 locale、日期库的 locale、页面标题。
- 日期、数字、相对时间用 `Intl` 按当前语言格式化,时间按浏览器的时区显示,悬停时显示完整时间。
- 两种语言的 key 必须完全一致,用脚本检查,缺少或多余时 CI 失败。
- **后端返回的 `message` 只有中文。** 所以错误提示按 `errorCode` 在前端翻译(见第 8 节),证书的 `lastError`、操作日志的 `detail` 这类后端生成的文字原样显示,不翻译。

## 7. 登录和会话

后端没有会话接口。每个请求都带 `Authorization: Bearer <API Key>`。

- 登录页只有一个 API Key 输入框和“Remember me on this device”复选框。提交前去掉首尾空格,只接受可见的 ASCII 字符。
- 用 `GET /api/v1/me` 验证密钥。成功后保存密钥和当前用户(编号、用户名、角色)。
- **不勾选“记住我”**:密钥存 `sessionStorage`,关闭标签页后失效。**勾选**:存 `localStorage`,直到退出登录。同一时间只存在一处。
- 打开页面时如果有保存的密钥,先用 `GET /api/v1/me` 验证,失败就清除。
- 任何请求返回 401 时:清除密钥和查询缓存,跳到登录页,并说明登录已失效。
- 退出登录时清除密钥和查询缓存。用了“记住我”时,其他标签页也要一起退出。
- 密钥只出现在 `Authorization` 请求头里。不放进地址、查询 key、日志和错误信息。
- “我的 API Key”列表里,与当前密钥开头相同的那一项标为“当前使用”。删除它之前提醒会退出登录。

## 8. 请求和错误处理

所有请求走 `shared/api` 里的一个封装,地址是同源的 `/api/v1/…`。

- 返回格式是 `{ code, message, data, traceId }`,出错时多出 `errorCode`,部分错误有 `details`。封装负责取出 `data`,出错时抛出统一的错误对象,带上状态码、`errorCode`、`message`、`details`、`traceId`(响应体里没有时取 `X-Trace-Id` 响应头)。
- 204 没有响应体。
- **有些响应不是这个格式**:Kong 直接拒绝的请求(IP 不在白名单的 403、用 HTTP 调用的 426)、网关错误(502、503、504)、网络不通。封装要能处理,不能因为解析 JSON 失败而抛出难懂的错误。
- 请求可以取消。页面离开或条件变化时取消没有完成的请求。

错误提示:

- 按 `errorCode` 显示当前语言的说明。`docs/api.md` 的“错误码”一节列出的每一个都要有对应的翻译。不认识的 `errorCode` 显示通用说明,并附上后端的 `message`。
- 能对应到字段时,标在字段上。例如 `DOMAIN_CONFLICT` 的 `details.domains` 标出哪些域名冲突,`UPSTREAM_NOT_FOUND` 标到对应的规则。
- `RETRY_COOLDOWN` 用 `details.retryAt` 显示什么时候可以重试。
- `KONG_UNAVAILABLE`(503)说明修改已经回滚,可以重试。`CHANGE_QUEUE_TIMEOUT`(503)说明前面排队的修改太多,这次修改没有执行,可以稍后重试。`KONG_REJECTED`(422)说明修改已经回滚,需要调整内容。
- 500 和不认识的错误显示 `traceId`,可以一键复制。
- 修改类请求不自动重试。查询类请求可以有限地重试,4xx 不重试。

## 9. 必须遵守的接口行为

这些在 `docs/api.md` 里都有说明,容易做错,单独列出:

1. **`PUT /api/v1/sites/{id}` 要提交全部内容。** 没有传的访问控制设置会被取消,没有传的 `readTimeout` 会恢复默认值。只有 `owner`、`externalRef`、`stripPrefix` 不传时保持不变。所以保存时要带上所有字段,包括表单里没有改动的。每条规则要带上响应里的 `ruleId`,新增的规则不带:带编号的规则可以改路径、调顺序,编号和限流计数都保留;不带的按路径对应,改了路径就变成新规则。新建站点时不能带 `ruleId`。见 `docs/api.md` 的“规则编号”。修改站点时传 `preservePlugins: true`,不要带旧的访问控制字段 `ipAllow`、`ipDeny`、`requireKey`、`rateLimit`,它们只表示本层的覆盖,与新字段混用返回 422。新增的规则在同一次 `PUT` 里用 `initialPlugins` 带上插件,不要先保存规则再补插件;没有选择插件时也要传 `"initialPlugins": {}`,否则同时删除了有插件的规则时返回 409。
2. **增加、移除、移动域名只用专门的接口**,不用 `PUT`。`PUT` 里没有列出的域名会被移除,所以保存站点设置时,`domains` 用保存前重新读取的最新值,不用打开表单时的旧值。
3. `PUT` 的 `domains` 不能为空,而站点的域名是可以被全部移除的。站点没有域名时,提示先增加域名再修改设置。这是后端的现状,不要想办法绕过。
4. 增加和移动域名单次最多 1000 个。超过时前端分批提交,显示进度,最后汇总结果。
5. 增加域名返回 200 和逐个结果(`added`、`exists`、`conflict`、`invalid`)。部分成功是正常情况。结果里的说明按 `status` 在前端翻译。
6. 移动域名是全有或全无:只要有一个域名不属于本站点,就全部不移动。
7. 上传 zip 的请求体就是文件本身,`Content-Type: application/zip`。返回 201 表示新建了版本并已生效,返回 200 表示内容与正在使用的版本相同、没有新建。上传超时后可以直接重试。
8. 站点没有 `STATIC` 规则时不能上传(`STATIC_RULE_REQUIRED`)。界面上提前判断,不要等后端报错。
9. API Key 和访问密钥的完整内容只在创建时返回一次,之后只能看到开头几位。
10. `externalRef`:修改时不传表示不变,传空字符串表示取消。
11. 新建 API Key 的过期时间不能晚于当前使用的密钥。
12. 操作日志用 `limit` 和 `before` 向前翻页,没有总数。
13. 内置管理员 `admin` 不能停用、降级或删除。名下还有站点的用户不能删除。正在使用的后端不能删除。
14. `GET /api/v1/certificates` 用 `limit` 和 `before` 向前翻页,没有总数,返回的条数少于 `limit` 时就是最后一页。各种状态的数量从 `GET /api/v1/overview` 取。这两个接口都不包含管理域名的证书,它在 `GET /api/v1/system/status` 里。
15. `GET /api/v1/sites` 一次返回全部站点,每个站点带全部域名,没有分页和搜索参数。响应用 gzip 压缩,浏览器会自动解压。
16. `GET /api/v1/search` 每个类别最多返回 `limit` 个(1 到 20),`hasMore` 为 `true` 时还有更多,没有总数。普通用户得到的 `users` 是 `null`,不是空数组。`q` 去掉首尾空格后为空时返回 422,所以没有输入时不要请求。

前端的校验要与后端一致(长度、格式、数量上限、限流次数的大小关系、读超时的范围等,见 `docs/api.md` 和 OpenAPI),让大部分错误在提交前就能发现。最终以后端的结果为准。

## 10. 页面功能

布局和视觉以设计稿为准。**设计稿与本文不一致时,功能和接口以本文为准,并告诉我。**

每个页面都要有加载中(骨架屏)、空、出错三种状态。

### 整体框架

- 左侧导航(可以收起):Overview、Sites、Upstreams、API Keys;管理员多一组:Users、Audit Logs、Plugins(带“Soon”标记)、System Status。
- 顶栏:面包屑、全局搜索入口、系统健康指示(管理员)、API 文档链接(`/ui/docs`,新标签页)、语言切换、主题切换、用户菜单。
- 页面标题的格式:`页面名 · FairylandFuture Gateway`。

### 登录

见第 7 节。登录页也可以切换语言和主题。帮助文字说明内置管理员的密钥在服务器 `.env` 的 `GATEWAY_ADMIN_KEY` 里,并建议为自己创建单独的密钥。

### 总览

- 管理员看到整个网关,普通用户看到自己的站点,页面上说明当前的范围。
- 统计:站点数、域名数、后端数、证书按状态的数量。用 `GET /api/v1/overview`。四种状态的数量相加等于域名数;`renewalFailing` 包含在 `active` 里,`waitingDns` 包含在 `pending` 里。
- 需要处理的证书:签发失败、已过期、域名没有解析好、续期失败。显示域名、站点、原因,可以重试和查看。用 `GET /api/v1/certificates?attention=true`。它按域名绑定的先后倒序返回,没有总数:总数用总览里的 `failed`、`expired`、`renewalFailing`、`waitingDns` 相加得到;已经加载的条目在前端按严重程度排序;数量多时用 `limit` 和 `before` 继续加载。
- 系统健康(管理员):`GET /api/v1/system/status`。
- 最近操作(管理员):最近 8 条操作日志。
- 快捷操作:新建站点、登记后端(管理员)、创建 API Key。
- 还没有站点时显示三步引导:登记后端、新建站点并绑定域名、启用证书签发。
- 后端没有流量和性能数据,不做这类图表。

### 站点列表

- 列:名称、域名(前几个加数量)、规则、访问控制、所有者(管理员)、修改时间。
- 按名称、域名、外部标识搜索;按规则类型、访问控制、所有者筛选。
- `GET /api/v1/sites` 一次返回全部站点和它们的全部域名,所以搜索、筛选和排序都在前端完成,不再请求后端。
- 站点和域名可能很多,加载和渲染都要考虑数量。受 Kong 配置大小的限制,一套网关大约能容纳 1.6 万个带证书的域名,按这个数量保证流畅。

### 新建站点、规则与访问控制

一个分区的表单,新建和修改共用:

- 基本信息:名称、外部标识、所有者(只有管理员能选别人)、HTTPS 跳转。
- 域名:多行文本,一行一个,实时显示数量、重复和格式不正确的行。只在新建时出现,修改时在“域名与证书”里管理。
- 规则:路径、类型。`PROXY` 有后端、WebSocket、读超时;`STATIC` 有单页应用、去掉路径前缀。管理员可以在选择后端的地方就地登记新的后端。
- 插件:新建站点时,站点和每条新规则都可以选择插件(访问密钥、限流、IP 黑白名单、跨域、请求大小),用 `initialPlugins` 和站点一起提交;没有选择的插件继承上级。表单按 `GET /api/v1/plugins/{name}/schema` 生成。修改站点时已有规则的插件在“插件”标签页里编辑。
- 路径匹配规则的说明;设置读超时后不会自动重试的提示;网关前面有 CDN 时不要用 IP 名单和按 IP 限流的提示。
- 有未保存的修改时,离开页面要确认。

### 站点详情

- **概览**:域名数和证书状态、规则(只读)、访问控制摘要、当前发布版本、外部标识、创建和修改时间。
- **域名与证书**:一张表显示域名和它的证书(状态、到期时间、下次尝试时间、失败原因)。上万行时要流畅,使用虚拟滚动。可以搜索和按状态筛选。操作:增加(粘贴多行,显示逐个结果)、移除(单个和批量)、移动到另一个站点、重试单个证书、重试全部失败的证书。冷却期间重试按钮不可用,并显示可以重试的时间。有证书在等待签发时,定时刷新状态。
- **发布版本**:拖入或选择 zip 上传,显示进度,可以取消。版本列表:版本号、大小、文件数、SHA-256、发布时间、正在使用的标记。可以切换到任一版本,要确认。说明打包方法和大小上限。
- **插件**:站点和每条规则各一组。并排显示本层的选择(继承、覆盖、禁用)、最终结果和来源(`GET .../rules/{ruleId}/plugins/effective`)。继承时不要把上级的值填进本层的表单;“恢复继承”(`DELETE`)和“禁用”(`DISABLED`)是两个独立的操作。被全局强制覆盖的设置照常可以编辑,标明解除强制后恢复。IP 白名单区分“继承”(不传 `allow`)、“清空”(`[]`)和“指定名单”,黑名单显示全局强制的条数。在站点或规则上启用访问密钥时,站点还没有密钥要先提示。修改规则类型时,插件不再适用会返回 409,提示先删除那项设置。
- **访问密钥**:列表、创建、删除。创建后只显示一次。说明使用方法(`X-API-Key` 请求头),以及证书签发之前密钥会以明文传输。
- **设置**:名称、外部标识、HTTPS 跳转;转交所有者(管理员);删除站点,需要输入站点名称确认,并说明后果:所有域名立即停止访问,访问密钥和已发布的文件一起删除,不能恢复;有效的证书保留 7 天。

### 后端

列表、新建、修改、删除。普通用户只读。说明后端容器要加入 `fairylandfuture-gateway-net` 网络才能用容器名登记。

### 我的 API Key

列表(名称、开头几位、创建时间、过期时间、最近使用时间、状态)、创建(名称、过期时间)、删除。创建后只显示一次。

### 用户(管理员)

列表、新建、详情。详情里可以修改角色、启用或停用、管理这个用户的 API Key、删除用户。停用前说明后果:全部密钥立即失效,站点继续运行。

### 操作日志(管理员)

时间倒序,向下加载更多。列:时间、用户、方法、路径、状态码、说明、来源 IP。可以按用户、方法、状态码筛选已经加载的内容。

### 系统状态(管理员)

Kong 是否可以连接、配置是否一致、证书签发是否启用、证书机构(标明正式还是测试环境)、管理域名和它的证书。证书有失败原因时可以重新申请。定时刷新,页面不可见时暂停。

### 插件(管理员)

全局默认值和强制策略。列出插件目录和全局设置,每个插件可以设置、取消、强制或解除强制。提交前必须先调用 `preview` 展示影响:受影响的站点数和规则数,限制被放宽的规则数(`relaxedRuleCount`)和需要核对的规则数(`reviewRuleCount`)要醒目提示,即使相关规则没有出现在前 20 条明细里。强制会替换下级原来更严格的设置,提交前要说明。全局限流也作用于静态规则,单页应用首屏一次加载很多文件时可能触发 429,要提示。

### 全局搜索

- `⌘K` / `Ctrl K` 打开,顶栏也有入口。
- 搜索页面、站点(名称、域名、外部标识)、后端(名称、地址)、用户(管理员)。
- 站点、后端、用户用 `GET /api/v1/search` 搜索,不再加载全部列表。输入停顿约 200 毫秒后再请求,只显示最后一次输入的结果,旧的请求取消或丢弃。页面和操作在前端匹配。
- 匹配规则以后端为准:不区分大小写,按包含匹配,国际化域名按 punycode 匹配。结果已经排好序(完全相同、开头相同、包含),前端不再排序。
- 按域名匹配到的结果是它所属的站点,显示 `matchedDomain`;`matchedDomainCount` 大于 1 时一起显示数量。一个站点只出现一次。
- 某一类的 `hasMore` 为 `true` 时,在这一类末尾提供“查看全部”,跳到对应的列表页并带上关键字。
- 请求进行中输入不能卡顿;请求失败时在面板里提示,页面和操作仍然可以搜索。
- 可以执行的操作:新建站点、登记后端、创建 API Key、切换主题、切换语言、退出登录。
- 键盘上下选择、回车进入、Esc 关闭。没有输入时显示最近访问和常用操作。
- 优先用 Ant Design 的组件组合实现。

### 只显示一次的密钥

API Key 和访问密钥共用一个对话框:完整的密钥、复制按钮、使用示例、“只显示这一次”的提醒。不能通过点击空白处或 Esc 关闭,必须点“我已保存”。关闭后内存里不再保留完整的密钥。

## 11. 视觉与主题

> 开始前由我填写。**为空时先问我。**
>
> - 设计稿:本仓库的 `design/` 目录,先读 `design/README.md`。原始画布(私有,只有我能打开):<https://claude.ai/artifact/Ebf2zM7BKHDQG66u1cCV1r>
> - 选定的配色方案:**B · Iris(鸢尾紫)**
> - 亮色主题变量:见下方“主题变量”,与 `design/tokens/iris.light.json` 相同
> - 暗色主题变量:见下方“主题变量”,与 `design/tokens/iris.dark.json` 相同

- 主题变量集中放在 `shared/theme`。换配色时只改这一处。
- 三种模式:亮色、暗色、跟随系统。选择保存在浏览器里。页面加载时不能先闪一下错误的主题。
- 组件里不写死颜色。证书状态、系统状态、角色等的颜色和图标集中定义,各处复用同一个状态标签组件。
- 状态不只靠颜色表达,同时有图标或文字。
- 域名、路径、密钥、哈希、IP 用等宽字体。
- 字体用系统字体栈。不引入网络字体、外部图片和第三方资源。

### 主题变量

下面两份直接传给 `ConfigProvider` 的 `theme`:`token` 是全局变量,`components` 是组件变量。亮色配合 `theme.defaultAlgorithm`,暗色配合 `theme.darkAlgorithm`。变量名按 Ant Design 6.7.4 核对过。实施时版本不同的话,以官方文档为准。

亮色:

```json
{
  "token": {
    "colorPrimary": "#5145C7",
    "colorSuccess": "#1E7B3A",
    "colorWarning": "#9A5B00",
    "colorError": "#C0322B",
    "colorInfo": "#1765AD",
    "colorPrimaryHover": "#6558D6",
    "colorPrimaryActive": "#3F35A3",
    "colorPrimaryBg": "#EEEDFB",
    "colorPrimaryBgHover": "#E2E0F8",
    "colorPrimaryBorder": "#C2BDF0",
    "colorSuccessBg": "#EAF6EC",
    "colorSuccessBorder": "#B5DFC0",
    "colorWarningBg": "#FFF6E0",
    "colorWarningBorder": "#F0D08A",
    "colorErrorBg": "#FDECEA",
    "colorErrorBorder": "#F3B8B3",
    "colorInfoBg": "#E8F2FC",
    "colorInfoBorder": "#B3D3F2",
    "colorLink": "#5145C7",
    "colorTextBase": "#1A1B25",
    "colorBgBase": "#FFFFFF",
    "colorBgLayout": "#F3F4F8",
    "colorBgContainer": "#FFFFFF",
    "colorBgElevated": "#FFFFFF",
    "colorBorder": "#8A8D9E",
    "colorBorderSecondary": "#E4E5EC",
    "colorText": "#1A1B25",
    "colorTextSecondary": "#4C4F60",
    "colorTextTertiary": "#686B7D",
    "colorTextQuaternary": "#A6A9B8",
    "colorTextPlaceholder": "#686B7D",
    "colorFillAlter": "#F7F7FB",
    "colorFillSecondary": "#ECEDF3",
    "borderRadius": 6,
    "fontSize": 14,
    "controlHeight": 32,
    "fontFamily": "-apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, 'Noto Sans', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif",
    "fontFamilyCode": "ui-monospace, SFMono-Regular, 'SF Mono', Menlo, Consolas, 'Liberation Mono', monospace"
  },
  "components": {
    "Layout": {
      "headerBg": "#FFFFFF",
      "siderBg": "#FFFFFF",
      "headerHeight": 56,
      "headerPadding": "0 24px"
    },
    "Table": {
      "cellPaddingInlineMD": 16
    },
    "Switch": {
      "colorTextQuaternary": "#8A8D9E"
    }
  }
}
```

暗色:

```json
{
  "token": {
    "colorPrimary": "#B9B3FF",
    "colorSuccess": "#7FDC9A",
    "colorWarning": "#F2BC5C",
    "colorError": "#FF948A",
    "colorInfo": "#8CC2F5",
    "colorPrimaryHover": "#B5B0EC",
    "colorPrimaryActive": "#8D88C9",
    "colorPrimaryBg": "#25244A",
    "colorPrimaryBgHover": "#2E2C5C",
    "colorPrimaryBorder": "#46428F",
    "colorSuccessBg": "#14301F",
    "colorSuccessBorder": "#23583A",
    "colorWarningBg": "#3A2A0C",
    "colorWarningBorder": "#6B4E16",
    "colorErrorBg": "#3A1614",
    "colorErrorBorder": "#6E2A25",
    "colorInfoBg": "#102A44",
    "colorInfoBorder": "#1F4A75",
    "colorLink": "#A09BDC",
    "colorTextBase": "#E8E9F0",
    "colorBgBase": "#16171F",
    "colorBgLayout": "#0E0F14",
    "colorBgContainer": "#16171F",
    "colorBgElevated": "#1D1F2A",
    "colorBorder": "#696C80",
    "colorBorderSecondary": "#2A2C3A",
    "colorText": "#E8E9F0",
    "colorTextSecondary": "#ABAEBF",
    "colorTextTertiary": "#8B8EA1",
    "colorTextQuaternary": "#5D6072",
    "colorTextPlaceholder": "#8B8EA1",
    "colorFillAlter": "#1C1E28",
    "colorFillSecondary": "#262937",
    "borderRadius": 6,
    "fontSize": 14,
    "controlHeight": 32,
    "fontFamily": "-apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, 'Helvetica Neue', Arial, 'Noto Sans', 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif",
    "fontFamilyCode": "ui-monospace, SFMono-Regular, 'SF Mono', Menlo, Consolas, 'Liberation Mono', monospace"
  },
  "components": {
    "Layout": {
      "headerBg": "#16171F",
      "siderBg": "#16171F",
      "headerHeight": 56,
      "headerPadding": "0 24px"
    },
    "Table": {
      "cellPaddingInlineMD": 16
    },
    "Switch": {
      "colorTextQuaternary": "#696C80"
    },
    "Button": {
      "primaryColor": "#15133B"
    },
    "Tag": {
      "solidTextColor": "#FFFFFF"
    }
  }
}
```

- 暗色算法会把种子色与 `#141414` 按 85% 混合。实际显示的主色是 `#A09BDC`,成功 `#6FBE86`,警告 `#D1A351`,错误 `#DC8178`,信息 `#7AA8D3`。设计稿按实际显示的颜色绘制,不要为了对上 JSON 去改种子色。
- 各语义色的 `Bg` 和 `Border` 是手工指定的,不要删掉让算法推导。种子色为了对比度取得偏深,推导出的浅底色会发灰,对比度也不够。
- “已过期”“无法连接”两个实心标签的颜色不在主题变量里:亮色 `#B3261E`,暗色 `#C93B33`,白字。和主题变量一起放在 `shared/theme`。

### 与 Ant Design 默认样式不同的地方

“做法”一栏写着 JSON 的,已经包含在上面两份变量里,不用再做。

| 位置 | 与默认的差别 | 做法 |
|---|---|---|
| 控件边框 | 加深,与底色的对比度达到 3:1 | JSON:`colorBorder`。分隔线仍用 `colorBorderSecondary` |
| 说明文字、占位文字 | 加深,对比度达到 4.5:1 | JSON:`colorTextTertiary`、`colorTextPlaceholder` |
| 语义色的浅底和边框 | 手工指定 | JSON:`colorSuccessBg`、`colorSuccessBorder` 等 |
| 顶栏和侧边栏 | 底色与卡片相同。顶栏高 56,左右内边距 24 | JSON:`Layout` |
| 侧边栏尺寸 | 宽 232,收起后 64。宽度小于 992 时改为抽屉 | `Layout.Sider` 的 `width`、`collapsedWidth`;抽屉用 `Drawer` |
| 菜单选中项 | 字重 500 | 样式覆盖。底色、文字颜色、圆角用默认值 |
| 表格 | 中等行高,单元格左右内边距 16。不分页 | `size="middle"`;JSON:`Table`;`pagination={false}` |
| 控件高度 | 默认 32。表格里的操作按钮用小号 24,登录页用大号 40 | `size="small"`、`size="large"` |
| 开关的关闭态 | 轨道加深,对比度达到 3:1 | JSON:`Switch` |
| 暗色主题的主按钮 | 深色文字 | JSON:`Button.primaryColor` |
| 状态标签 | 浅底加边框 | `Tag` 用 `variant="outlined"`。6.x 默认是 `filled`,没有边框 |
| “已过期”“无法连接”标签 | 实心红底,白字 | `Tag` 用 `variant="solid"`,`color` 传上面的色值。暗色下文字保持白色,靠 JSON 里的 `Tag.solidTextColor` |
| 主色浅底标签 | `Tag` 没有这个预设 | 用 `colorPrimaryBg`、`colorPrimaryBorder`、`colorPrimary` 设置样式。不要把色值传给 `color`:它按固定亮度计算底色,暗色下不对 |
| 焦点环 | 2px,主色,向外偏移 2px | 全局 `:focus-visible` 样式。默认的焦点环太浅 |
| 空状态和结果页 | 用描边图标,不用内置插画 | `Empty` 的 `image`、`Result` 的 `icon` |
| 命令面板 | 没有现成的组件 | `Modal`(无标题、无页脚)里放无边框的 `Input` 和分组的 `Menu`。不从零实现控件 |

### 状态标签

状态标签都用 `Tag` 加 `icon`。每个状态的颜色、图标、文案都不同。“颜色”一栏是 `Tag` 的 `color`;“实心红”和“主色浅底”的做法见上表。

| 对象 | 状态 | 英文 | 中文 | 颜色 | 图标 |
|---|---|---|---|---|---|
| 证书 | `ACTIVE` | Active | 有效 | `success` | `CheckCircleOutlined` |
| 证书 | `ACTIVE`,带失败原因 | Active · renewal failed | 有效 · 续期失败 | `warning` | `ExclamationCircleOutlined` |
| 证书 | `PENDING` | Pending | 等待签发 | `processing` | `SyncOutlined`,旋转 |
| 证书 | `PENDING`,带失败原因 | Pending · DNS not ready | 等待签发 · 域名未解析 | `warning` | `ClockCircleOutlined` |
| 证书 | `FAILED` | Failed | 签发失败 | `error` | `CloseCircleOutlined` |
| 证书 | `EXPIRED` | Expired | 已过期 | 实心红 | `ExclamationCircleFilled` |
| 系统 | Kong 正常 | Healthy | 正常 | `success` | `CheckCircleOutlined` |
| 系统 | Kong 无法连接 | Unreachable | 无法连接 | 实心红 | `DisconnectOutlined` |
| 系统 | 配置与数据库一致 | In sync | 与数据库一致 | `success` | `CheckCircleOutlined` |
| 系统 | 配置不一致 | Out of sync | 不一致 | `warning` | `SyncOutlined` |
| 系统 | 证书签发已启用 | Enabled | 已启用 | `success` | `CheckCircleOutlined` |
| 系统 | 证书签发未启用 | Disabled | 未启用 | `default` | `StopOutlined` |
| 系统 | 证书机构是正式环境 | Production | 正式环境 | `default` | `SafetyCertificateOutlined` |
| 系统 | 证书机构是测试环境 | Staging | 测试环境 | `warning` | `ExperimentOutlined` |
| 用户 | 启用 | Enabled | 启用 | `success` | `CheckCircleOutlined` |
| 用户 | 停用 | Disabled | 停用 | `default` | `StopOutlined` |
| 用户 | 管理员 | Admin | 管理员 | 主色浅底 | `SafetyCertificateOutlined` |
| 用户 | 普通用户 | User | 普通用户 | `default` | `UserOutlined` |
| API Key | 有效 | Active | 有效 | `success` | `CheckCircleOutlined` |
| API Key | 即将过期 | Expires in N days | N 天后过期 | `warning` | `ClockCircleOutlined` |
| API Key | 已过期 | Expired | 已过期 | `error` | `CloseCircleOutlined` |
| API Key | 从未使用 | Never used | 从未使用 | `default` | `MinusCircleOutlined` |
| API Key | 当前登录用的密钥 | This session | 当前登录 | 主色浅底 | `LoginOutlined` |
| 发布版本 | 正在使用 | In use | 正在使用 | 主色浅底 | `CheckOutlined` |
| 规则类型 | `PROXY` | Proxy to upstream | 转发到后端 | `default` | `SwapOutlined` |
| 规则类型 | `STATIC` | Static files | 静态文件 | `default` | `FileTextOutlined` |
| 访问控制 | IP 白名单 | IP allowlist | IP 白名单 | `default` | `SafetyOutlined` |
| 访问控制 | IP 黑名单 | IP blocklist | IP 黑名单 | `default` | `StopOutlined` |
| 访问控制 | 访问密钥 | Access key | 访问密钥 | `default` | `KeyOutlined` |
| 访问控制 | 限流 | Rate limit | 限流 | `default` | `ThunderboltOutlined` |
| 操作日志 | 方法 `POST`、`PUT` | 原样显示 | 原样显示 | 主色浅底 | 无,等宽字体 |
| 操作日志 | 方法 `DELETE` | 原样显示 | 原样显示 | `error` | 无,等宽字体 |
| 操作日志 | 状态码 2xx | 原样显示 | 原样显示 | `success` | 无,等宽字体 |
| 操作日志 | 状态码 4xx | 原样显示 | 原样显示 | `warning` | 无,等宽字体 |
| 操作日志 | 状态码 5xx | 原样显示 | 原样显示 | `error` | 无,等宽字体 |

- 带失败原因的 `ACTIVE` 证书不算故障,旧证书还在用。`EXPIRED` 最严重,在列表里排在最前。
- 规则类型、访问控制、请求方法是类别,不是健康状态,用中性色或主色浅底,不借用成功、警告、错误的颜色。`DELETE` 和 4xx、5xx 除外。
- 顶栏的系统健康指示用同样的三种颜色,图标用实心的:正常是 `CheckCircleFilled` 和 “Healthy / 运行正常”;Kong 无法连接时整块变为错误色浅底,`CloseCircleFilled`,“Kong unreachable / Kong 无法连接”;配置不一致时整块变为警告色浅底,`ExclamationCircleFilled`,“Config out of sync / 配置不一致”。
- API Key 剩余多少天算“即将过期”,设计稿没有规定。实现前问我。

## 12. 交互标准

- 危险操作都要确认,并说明后果。删除站点和删除用户要输入名称确认。
- 操作成功有反馈。操作进行中按钮显示加载状态,不能重复提交。
- 表单校验即时、就地显示,提交失败时定位到第一个出错的字段。
- 空状态说明这是什么,并给出下一步的入口。
- 出错状态说明原因,可以重试。
- 长内容(域名、路径、失败原因、哈希)可以截断,但能看到完整内容并复制。
- 键盘可以完成全部操作,焦点清晰可见。对话框打开和关闭时焦点位置正确。对比度达到 WCAG 2.1 AA。尊重“减少动态效果”的系统设置。
- 桌面优先,1280 宽完整可用。768 和 390 宽度下可以使用:导航收为抽屉,表格横向滚动或改为卡片。

## 13. 安全

- 来自接口的内容一律按文本显示,不使用 `dangerouslySetInnerHTML`。
- 不加载任何第三方的脚本、字体、统计和错误上报。
- `index.html` 里没有内联脚本,才能使用严格的内容安全策略。
- 页面带 `<meta name="robots" content="noindex">`。
- 外部链接用 `rel="noopener noreferrer"`。
- 密钥的保存和使用见第 7 节。

## 14. 测试

- **单元测试**:`model` 和 `shared/lib` 里的纯函数,尤其是各种校验、站点表单与请求体之间的转换、错误码到提示的对应。
- **组件测试**:请求封装(各种响应格式和错误)、会话(登录、401、记住我)、权限(导航和路由守卫)、站点表单、增加域名的结果、只显示一次的密钥对话框。接口用 MSW 模拟。
- **端到端测试**:Playwright 跑构建后的产物,接口用模拟数据,不依赖真实的网关。至少覆盖:
  1. 登录,以及错误的密钥;
  2. 不勾选和勾选“记住我”后重新打开页面;
  3. 管理员和普通用户看到的导航不同,普通用户不能进入管理员页面;
  4. 新建站点;
  5. 增加域名,结果里有成功也有失败;
  6. 上传 zip,再切换回旧版本;
  7. 创建 API Key,完整的密钥只显示一次;
  8. 切换语言后停留在同一个页面,地址的前缀改变;
  9. 切换主题后刷新仍然保留;
  10. 请求返回 401 后回到登录页,登录后回到原来的页面;
  11. 全局搜索并跳转。
- 两种语言都要跑到:至少登录和新建站点各跑一遍中文。

## 15. 镜像

gateway 的 `deploy/dev/docker-compose.yml` 和 `deploy/prod/docker-compose.yml` 已经定义了 `admin-web` 服务,镜像必须满足它的约定:**容器内监听 8080,只用 HTTP**。

### Dockerfile

- 多阶段构建。构建阶段加 `--platform=$BUILDPLATFORM`:产物与 CPU 架构无关,只在构建机器的架构上构建一次,多架构镜像共用。
- 运行阶段用不以 root 运行的 nginx。镜像里只有构建产物和 nginx 配置,没有源码和 `node_modules`。
- 依赖按锁文件安装,并使用构建缓存。
- `.dockerignore` 只放行构建需要的文件。

### nginx

| 路径 | 行为 |
|---|---|
| `/assets/` | 带哈希的静态资源,缓存一年(`immutable`)。文件不存在时返回 404,不能返回 `index.html` |
| `/healthz` | 返回 200,供健康检查使用 |
| `/api/` | 转发给 `MANAGER_URL` |
| `/ui/docs`、`/ui/api-docs`、`/ui/swagger-ui/` | 转发给 `MANAGER_URL`。这几个响应的安全响应头由 manager 设置,nginx 不要重复添加 |
| 其他 | 返回 `index.html`,不缓存(`no-cache`)。`/zh-CN/…` 也在这里 |

- **为什么要转发 `/api/`**:通过管理域名访问时,Kong 直接把 `/api/` 转给 manager,不经过这个容器。但通过 SSH 隧道打开容器的 8089 端口时,请求会全部发到这里,所以镜像自己要能转发,否则登录不了。
- `MANAGER_URL` 是容器的环境变量,默认 `http://manager:8080`。
- **manager 连不上时,容器也必须能启动并提供页面。** nginx 默认在启动时解析后端的地址,解析失败就起不来,要避免这种情况。manager 重建换了 IP 之后,也要能在短时间内跟上。
- 转发 `/api/` 时不限制请求体大小,也不缓冲请求体:上传的 zip 默认可以到 200 MB,大小由 manager 判断。超时不短于 600 秒。
- 开启压缩。
- 页面的安全响应头:内容安全策略(只允许同源的脚本、请求和图片;不允许被其他网站嵌入;`base-uri` 和 `form-action` 为 `'none'`)、`X-Content-Type-Options: nosniff`、`Referrer-Policy: no-referrer`。Ant Design 在运行时插入样式,`style-src` 做不到只允许同源时可以加 `'unsafe-inline'`,在 README 里说明原因。

### 本机开发

- `pnpm dev` 启动开发服务器,把 `/api/` 和 API 文档的路径代理到本机的 manager,地址由 `VITE_DEV_API_TARGET` 指定,默认 `http://127.0.0.1:8088`。
- 提供 `.env.example`。

### 冒烟检查

写一个脚本,构建镜像并启动容器(不需要 manager),检查:

- 容器在没有 manager 时可以启动;
- `/`、`/sites`、`/zh-CN/sites/1` 返回页面;
- 不存在的 `/assets/x.js` 返回 404;
- `/healthz` 返回 200;
- 页面带有安全响应头,`index.html` 不缓存,`/assets/` 下的文件长期缓存;
- `/api/v1/me` 在 manager 不可用时返回 5xx,而不是页面。

**需要连接真实的网关联调,或者要改动 `../fairylandfuture-gateway` 的 `.env`、启动或停止它的容器时,先问我。**

## 16. 发布

工作流的写法、Action 的版本、注释风格都与 `../fairylandfuture-gateway/.github/workflows/manager-image.yml` 保持一致。

| 触发条件 | 更新的标签 |
|---|---|
| 推送到 `main`,或向 `main` 提交 PR | `latest` |
| 推送版本标签,如 `v0.1.0`、`v1.0.0-rc1` | 同名标签,同时更新 `latest` |

- 镜像:`ghcr.io/fairylandtech/fairylandfuture/fairylandfuture-gateway-ui`。组织名取自 `github.repository_owner`,由 metadata-action 转成小写。
- 平台:`linux/amd64` 和 `linux/arm64`。
- 来自 fork 的 PR 只构建,不推送。
- 同一分支或 PR 有新提交时,取消还没完成的旧构建。
- 权限只要 `contents: read` 和 `packages: write`,用 `GITHUB_TOKEN` 登录 ghcr.io。
- 与 manager 的工作流有一处不同:**先检查,再发布**。检查的任务依次运行代码检查、类型检查、语言文件检查、单元和组件测试、构建、端到端测试、镜像冒烟检查。检查失败时不推送镜像。

## 17. 仓库里的其他文件

- `README.md`(中文,与 gateway 仓库一致):这是什么;与 gateway 一起部署的方法(`COMPOSE_PROFILES=web`、`GATEWAY_WEB_URL=http://admin-web:8080`、`WEB_VERSION`,详细步骤链接到 gateway 的 `docs/operations.md`);通过 SSH 隧道打开的方法;本机开发;目录结构、分层约定和命名规范;测试;构建和发布镜像;镜像的环境变量。
- `AGENTS.md` 和 `CLAUDE.md`(内容为 `@AGENTS.md`):**已经有了,沿用,不要重写。** `AGENTS.md` 里已经写好技术栈、分层、命名、提交规范和工作方式,开始前先读。工程搭好之后只更新两处:“现在的状态”一节,以及最后的“常用命令”一节(补上开发、检查、测试、构建的命令)。它与本文不一致时以本文为准,并告诉我。
- `design/`:已经有了,是设计稿,只作参考。不参与构建、代码检查和测试,`.dockerignore` 不放行它,`design/screens/` 不要手改。
- `LICENSE`:与 gateway 仓库相同,Apache License 2.0。
- `.gitignore`(要忽略 `.DS_Store`)、`.editorconfig`、`.nvmrc`。

## 18. 工作方式

1. **先搭骨架,再停下来让我确认。** 骨架包括:工程和工具链、分层和边界检查、主题、带语言前缀的路由、整体框架、请求封装、登录和会话、Dockerfile 和 nginx、发布工作流、各类测试各有一个能跑通的例子。给我看目录结构和关键约定,我确认后再继续。
2. 之后按这个顺序做,每一步完成后告诉我做了什么、怎么验证的:
   - 站点:列表、新建、详情的各个标签页;
   - 后端、我的 API Key、用户、操作日志、系统状态;
   - 总览、全局搜索、插件(站点和规则的插件、全局默认值、预览);
   - 端到端测试、文档、无障碍和窄屏的检查。
3. 每一步结束时,代码检查、类型检查、测试和构建都要通过。没有运行的检查要明说,不要说成通过。
4. 提交信息用中文,写清楚做了什么。**不写 `Co-Authored-By`。** 一个提交只做一件事。不要直接推送,推送和发布版本标签由我决定。
5. 发现后端接口有问题或不够用时,告诉我,不要在前端绕过,也不要修改 gateway 仓库。
6. 不做范围以外的事情:不加监控图表,不做多套网关的管理,不提供直接编辑 Kong 配置的入口。

## 19. 验收清单

- [ ] 旧管理页面的功能全部覆盖,`docs/api.md` 接口列表里的每个接口都有对应的界面操作。
- [ ] 管理员和普通用户看到的内容符合权限表。
- [ ] 英文在根路径,中文在 `/zh-CN`。切换语言后页面不变。两种语言的 key 一致,界面上没有写死的文案。
- [ ] 亮色、暗色、跟随系统都正常,刷新后保留,加载时不闪烁。
- [ ] “记住我”的两种情况符合第 7 节。密钥没有出现在地址和日志里。
- [ ] 第 9 节的每一条接口行为都处理正确。
- [ ] 一个站点有 10000 个域名时,“域名与证书”页面滚动和搜索流畅。
- [ ] 分层和命名符合第 4、5 节,边界检查在 CI 里生效。
- [ ] 代码检查、类型检查、单元和组件测试、端到端测试、构建全部通过。
- [ ] 镜像以非 root 运行,监听 8080,冒烟检查通过,没有 manager 时也能启动。
- [ ] 工作流的触发条件和标签规则与 manager 镜像一致,检查失败时不推送。
- [ ] README 写清了开发、测试、构建,以及与 gateway 一起部署的方法。
