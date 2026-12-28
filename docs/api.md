# API 使用说明

管理页面由单独部署的前端提供,见[管理页面](operations.md#管理页面)。

每个接口的参数和返回内容见 Swagger 文档:

| 地址           | 内容                                                           |
|----------------|----------------------------------------------------------------|
| `/ui/docs`     | Swagger UI,点击 Authorize 填写 API Key 后可以直接调用接口      |
| `/ui/api-docs` | OpenAPI 3.1 的 JSON,可以导入 Postman、Apifox,或用来生成客户端 |

打开文档不需要密钥,调用接口需要。在文档里调用的是真实的网关,修改会立即生效。

## 调用方式

从公网调用 API 需要设置[管理域名](operations.md#管理域名)。没有设置时,API 只监听服务器本机的
8088,从自己的电脑调用要先建立隧道:

```text
ssh -L 8088:127.0.0.1:8088 用户@服务器
```

所有请求都要带 `Authorization: Bearer <API Key>`。内置管理员 `admin` 的密钥是 `.env` 里的 `GATEWAY_ADMIN_KEY`。

```text
POST /api/v1/upstreams
{ "name": "order-api", "targets": ["backend:8080"] }

POST /api/v1/sites
{
  "name": "订单接口",
  "domains": ["api.example.com"],
  "rules": [
    { "path": "/",   "type": "PROXY", "upstream": "order-api" },
    { "path": "/ws", "type": "PROXY", "upstream": "order-api", "websocket": true }
  ]
}
```

后端容器要加入 `fairylandfuture-gateway-net` 网络,才能用容器名登记。也可以填写内网 IP 或域名。

请求带 `Accept-Encoding: gzip` 时,超过 2 KB 的响应会压缩,例如带全部域名的站点列表。浏览器会自动处理,curl 要加 `--compressed`。

## 返回格式

成功和出错使用相同的 JSON 格式:

```json
{
  "code": 201,
  "message": "成功",
  "data": { "id": 1, "name": "order-api", "targets": ["backend:8080"] },
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b"
}
```

- `code` 与 HTTP 状态码相同,含义见[状态码](#状态码)。
- `data` 是接口返回的内容,列表接口返回数组。出错时为 `null`。
- 出错时多一个 `errorCode`,部分错误还有 `details`。程序应该用 `errorCode` 判断原因,`message` 是给人看的,文字可能会改。见[错误码](#错误码)。
- 删除成功时返回 `204`,没有内容。
- Kong 直接拒绝的请求不经过 manager,不是这个格式,例如用 HTTP 调用管理 API,或 IP 不在白名单里。

## 路径匹配

规则的 `path` 按完整的路径段匹配,较长的路径优先:

| `path`  | 类型     | 匹配                                                        | 不匹配                |
|---------|----------|-------------------------------------------------------------|-----------------------|
| `/auth` | `PROXY`  | `/auth`、`/auth/login`                                      | `/authorize`          |
| `/auth/`| `PROXY`  | `/auth/login`                                               | `/auth`、`/authorize` |
| `/docs` 或 `/docs/` | `STATIC` | `/docs/`、`/docs/a.js`。`/docs` 用 301 跳转到 `/docs/`,保留查询参数 | `/docsx`   |

`PROXY` 规则把完整的路径原样转发给后端,不去掉前缀。没有匹配的规则时返回 404。

## 规则编号

每条规则有一个编号 `ruleId`,由网关分配,在站点的响应里返回:

```json
"rules": [
  { "ruleId": 1, "path": "/",    "type": "PROXY", "upstream": "order-api" },
  { "ruleId": 2, "path": "/v2/", "type": "PROXY", "upstream": "order-api" }
]
```

修改路径、调整顺序时编号不变。Kong 里这条规则的服务按编号命名,名称也不变,限流计数不会因为改名而清零。

修改站点(`PUT /api/v1/sites/{id}`)时要提交全部规则,按下面的方式对应原有的规则:

1. 带 `ruleId` 的,对应这个编号的规则,可以同时修改 `path` 和其他设置。编号必须属于本站点,同一个编号只能出现一次,否则返回 `422`,不会改为按路径对应。
2. 不带 `ruleId` 的,对应路径完全相同、还没有被第 1 步对应的规则。`/api` 和 `/api/` 是不同的路径。
3. 没有对应的是新规则,得到新的编号。没有被对应的原有规则会被删除。

对应的结果与规则的提交顺序无关。例如把上面的两条规则交换路径和顺序:

```text
PUT /api/v1/sites/1
{
  "name": "订单接口",
  "domains": ["api.example.com"],
  "rules": [
    { "ruleId": 1, "path": "/v2/", "type": "PROXY", "upstream": "order-api" },
    { "ruleId": 2, "path": "/",    "type": "PROXY", "upstream": "order-api" }
  ]
}
```

- 新建站点时不能填写 `ruleId`。
- 不传 `ruleId` 的调用方仍然可以使用:只改名称、域名、顺序或其他设置时编号不变;改了路径的规则会变成新规则,原来的编号随旧规则删除。
- 静态规则不传 `stripPrefix` 时,沿用对应的原有静态规则的设置,带 `ruleId` 改了路径也一样。不带 `ruleId`、只增删了路径末尾的 `/` 时,虽然是新规则,也沿用原来那条静态规则的 `stripPrefix`。由 `PROXY` 改为 `STATIC` 的规则按新规则处理,默认为 `true`。

## 静态站点

1. 新建带 `STATIC` 规则的站点,可以和 `PROXY` 规则一起使用:

   ```text
   POST /api/v1/sites
   {
     "name": "官网",
     "domains": ["www.example.com"],
     "rules": [
       { "path": "/",     "type": "STATIC", "spaFallback": true },
       { "path": "/api/", "type": "PROXY",  "upstream": "order-api" }
     ]
   }
   ```

2. 进入打包目录,压缩**里面的内容**,让 `index.html` 位于 zip 的根目录:

   ```text
   cd dist && zip -r ../dist.zip .
   ```

3. 上传后立即生效,不影响正在访问的用户:

   ```text
   curl -X POST http://127.0.0.1:8088/api/v1/sites/1/releases \
     -H "Authorization: Bearer <密钥>" -H "Content-Type: application/zip" --data-binary @dist.zip
   ```

4. 回滚:`POST /api/v1/sites/1/releases/{版本号}/activate`。

- 规则的 `path` 不是 `/` 时,查找文件前先去掉它。例如规则是 `/aaaa` 时,`/aaaa/` 返回 zip 里的 `index.html`,`/aaaa/js/app.js` 返回 `js/app.js`。网页里引用资源要用相对路径,或者带上这个前缀(Vite 的 `base`)。
- 0.2.1 及以前的规则不去掉前缀,升级后保持不变,响应里的 `stripPrefix` 为 `false`。修改站点时传 `"stripPrefix": true` 可以改用新的方式。
- 没有发布过时返回 404。不会列出目录内容。
- 上传的内容与正在使用的版本相同(按 SHA-256 比较)时,不新建版本,返回 `200` 和当前版本;新建时返回 `201`。所以上传超时后可以直接重试。
- 新版本完整解压并检查后才切换。上传失败时继续使用旧版本。
- `spaFallback` 为 `true` 时,找不到的路径返回 `index.html`,适合 Vue、React 等单页应用。默认为 `false`,返回 404。
- `/assets/` 下的文件缓存一年,文件名应带哈希(Vite 默认如此);其他文件每次都向服务器确认。
- `.env`、`.git` 等以点开头的文件不对外提供。
- 默认保留最近 5 个版本,自动清理更早的,正在使用的版本始终保留。大小和文件数的限制见[上限和默认值](#上限和默认值)。
- 文件保存在数据目录的 `sites` 里,由 `deploy/dev/backup.sh` 和数据库一起备份。

## 增加和移除域名

一个站点可以绑定很多域名,它们访问同一份静态文件。只增加或移除域名时,用下面的接口,不要用 `PUT /api/v1/sites/{id}`:它要提交全部内容,并发修改会互相覆盖。

```text
POST /api/v1/sites/1/domains
{ "domains": ["new.example.com", "www.example.com", "taken.example.com", "bad_name"] }
```

逐个返回结果,顺序与请求相同。有的域名不能使用时,其他域名仍然会增加,状态码是 `200`:

```json
{
  "code": 200,
  "message": "成功",
  "data": [
    { "input": "new.example.com", "domain": "new.example.com", "status": "added", "message": null },
    { "input": "www.example.com", "domain": "www.example.com", "status": "exists", "message": "域名已在本站点" },
    { "input": "taken.example.com", "domain": "taken.example.com", "status": "conflict", "message": "域名已被其他站点占用" },
    { "input": "bad_name", "domain": null, "status": "invalid", "message": "域名格式不正确:bad_name" }
  ],
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b"
}
```

- 移除:`DELETE /api/v1/sites/1/domains/new.example.com`,返回 `204`。域名立即停止访问。已经移除过时也返回 `204`。
- 移动:`POST /api/v1/sites/1/domains/move`,内容为 `{ "targetSiteId": 2, "domains": ["new.example.com"] }`,返回目标站点。一次生效,证书一起保留。只要有一个域名不在站点 1 里,就全部不移动。
- 三个接口都可以并发调用和重试。单次最多提交 1000 个域名。
- 增加后超过站点的域名上限时,全部不增加,返回 `422` 和 `DOMAIN_LIMIT_EXCEEDED`。
- 可以移除最后一个域名,站点和已发布的文件保留。
- 域名移除或站点删除后,有效的证书默认保留 7 天。期间同一用户重新绑定时直接使用,不重新签发。换成其他用户时不能使用。
- 管理员可以把域名移到其他用户的站点,这时证书也跟着移动。

## 外部标识

新建站点时可以带上自己系统里的编号 `externalRef`,最长 100 个字符,同一所有者内不能重复。创建后没有收到响应时,用它确认站点是否已经建好:

```text
GET /api/v1/sites?externalRef=order-42
```

返回数组,没有时为空。用相同的 `externalRef` 再次新建会得到 `409`,已有站点的编号在 `details.siteId` 里:

```json
{
  "code": 409,
  "message": "externalRef 已被站点 12 使用:order-42",
  "data": null,
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b",
  "errorCode": "EXTERNAL_REF_CONFLICT",
  "details": { "siteId": 12, "externalRef": "order-42" }
}
```

修改站点时不传表示不变,传空字符串表示取消。

## 证书

`GET /api/v1/sites/{id}/certificates` 返回每个域名的证书状态,含义见[证书](operations.md#证书)。每个域名单独签发、续期和重试,一个域名失败不影响其他域名。

修好问题后可以立即重试一个域名:

```text
POST /api/v1/sites/1/certificates/www.example.com/retry
```

距离这个域名上次尝试不到 15 分钟时返回 `409`,`details.retryAt` 是可以重试的时间:

```json
{
  "code": 409,
  "message": "距离上次尝试不到 15 分钟,可以在 2026-12-17T04:22:10Z 之后重试",
  "data": null,
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b",
  "errorCode": "RETRY_COOLDOWN",
  "details": { "retryAt": "2026-12-17T04:22:10Z" }
}
```

`POST /api/v1/sites/{id}/certificates/retry` 重试站点全部失败的证书,跳过其中还在等待的域名。

## 总览

`GET /api/v1/overview` 返回站点、域名、后端的数量,以及证书按状态的数量。管理员得到整个网关的,普通用户得到自己站点的:

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "sites": 12,
    "domains": 1340,
    "upstreams": 5,
    "certificates": { "active": 1300, "pending": 30, "failed": 8, "expired": 2, "renewalFailing": 3, "waitingDns": 12 }
  },
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b"
}
```

- 每个域名一张证书,`active`、`pending`、`failed`、`expired` 相加等于 `domains`。刚绑定、还没有开始申请的域名算在 `pending` 里。
- `renewalFailing` 是证书有效、但最近一次续期失败的数量,包含在 `active` 里。`waitingDns` 是域名还没有解析到网关的数量,包含在 `pending` 里。
- `upstreams` 是全部后端的数量,不区分所有者。
- 不包含管理域名的证书,它在 `GET /api/v1/system/status` 里。

`GET /api/v1/certificates` 跨站点列出证书,每个域名一条。除了[站点的证书](#证书)里的字段,还有所属站点的 `siteId`、`siteName` 和所有者 `owner`。普通用户只得到自己站点的,同样不包含管理域名的证书。

| 参数             | 作用                                                                                     |
|------------------|------------------------------------------------------------------------------------------|
| `state`          | 只返回这种状态的:`PENDING`、`ACTIVE`、`FAILED`、`EXPIRED`                                |
| `attention=true` | 只返回需要处理的:`FAILED`、`EXPIRED`,或 `lastError` 有值                                |
| `q`              | 只返回域名里包含这段内容的,不区分大小写,最长 253 个字符。国际化域名按 punycode 匹配      |
| `limit`          | 返回的条数,默认 100,最多 500                                                           |
| `before`         | 翻页时填写上一页最后一条的 `id`                                                          |

新绑定的域名在前。参数可以一起使用。没有总数:返回的条数少于 `limit` 时就是最后一页,各种状态的数量可以从总览里得到。

## 搜索

`GET /api/v1/search?q=shop` 按关键字同时搜索站点、后端和用户,结果按类别分组:

```json
{
  "code": 200,
  "message": "成功",
  "data": {
    "sites": {
      "items": [
        { "id": 12, "name": "Shop", "owner": "alice", "externalRef": "order-42",
          "domainCount": 1000, "matchedDomain": "www.shop.example.com", "matchedDomainCount": 3 }
      ],
      "hasMore": false
    },
    "upstreams": {
      "items": [
        { "id": 3, "name": "shop-api", "targets": ["shop-backend:8080"], "matchedTarget": "shop-backend:8080" }
      ],
      "hasMore": false
    },
    "users": {
      "items": [
        { "id": 5, "name": "shop-ops", "role": "USER", "enabled": true, "createdAt": "2026-12-01T08:00:00Z" }
      ],
      "hasMore": false
    }
  },
  "traceId": "4bac66ceb4fc4ad8919d96eb2930409b"
}
```

| 参数    | 作用                                                                              |
|---------|-----------------------------------------------------------------------------------|
| `q`     | 关键字,必填。去掉首尾空格后 1 到 253 个字符                                       |
| `limit` | 每个类别最多返回的数量,默认 5,范围 1 到 20,超出时取最接近的值                   |

- 不区分大小写,按包含匹配。`%` 和 `_` 按字面匹配。国际化域名按 punycode 匹配。
- **站点**:名称、`externalRef` 或任意一个域名包含关键字即可,一个站点只出现一次。`matchedDomain` 是按绑定顺序第一个包含关键字的域名,`matchedDomainCount` 是包含关键字的域名数量;只有名称或 `externalRef` 匹配时,分别为 `null` 和 `0`。`domainCount` 是站点全部域名的数量。
- **后端**:名称或任意一个地址(`主机:端口`)包含关键字即可。`matchedTarget` 是第一个包含关键字的地址,只有名称匹配时为 `null`。
- **用户**:按用户名匹配。只有管理员有这一类,普通用户得到的 `users` 是 `null`。
- 普通用户只搜索自己的站点,别人站点的名称和域名都不会出现。后端所有用户都能搜索,与后端列表相同。
- 每个类别里,与关键字完全相同的在前,其次是开头相同的,最后是包含的,同一档按名称排序。
- `hasMore` 为 `true` 时还有更多结果没有返回,没有总数。需要全部结果时,用各自的列表接口。
- 没有传 `q` 时返回 `400`。`q` 去掉首尾空格后为空,或超过 253 个字符时,返回 `422` 和 `VALIDATION_FAILED`。

## 读超时

Kong 把请求转发给后端后,默认最多等待 60 秒。后端需要更长时间才开始返回时,在 `PROXY` 规则上设置 `readTimeout`,单位是秒,范围是 1 到 3600:

```text
{ "path": "/api/upgrade/", "type": "PROXY", "upstream": "order-api", "readTimeout": 360 }
```

- 计算的是两次收到数据之间的间隔,不是总时长。持续有数据返回的下载不受影响。
- 超时后访客得到 `504`。
- SSE(`text/event-stream`)不会被缓冲,后端发出的事件立即到达访客。两个事件的间隔可能超过 60 秒时,要设置 `readTimeout`。
- **设置后,请求失败时不会自动重试。** 没有设置的规则使用 Kong 的默认值,最多重试 5 次,读超时也会重试(`POST` 和 `PATCH` 除外),后端可能重复执行同一个操作。不重试的代价是:有多个后端地址时,其中一个连接不上,请求会直接失败,不会换到另一个。
- `websocket` 为 `true` 时,默认值是 3600 秒。同时设置了 `readTimeout` 时,以 `readTimeout` 为准。
- 修改站点时没有传 `readTimeout`,会恢复为默认值。

## 访问控制

IP 黑白名单、访问密钥、限流、跨域和请求大小限制都是插件,可以设置在三层:

| 层级 | 谁能设置 | 作用范围 |
|------|----------|----------|
| 全局 | 管理员 | 这套网关的全部业务站点。不影响管理 API、API 文档和证书验证 |
| 站点 | 管理员、站点所有者 | 站点的全部规则 |
| 规则 | 管理员、站点所有者 | 这一条规则 |

规则继承站点,站点继承全局,每个插件单独计算。规则之间没有继承关系:`/api/orders` 不继承 `/api`,两条规则都直接继承站点。插件不适用于规则的类型时(例如访问密钥只用于 `PROXY`),上级的设置对这条规则不起作用。

访客的请求被拒绝时,由 Kong 直接返回:

| 状态码 | 原因                                                             |
|--------|------------------------------------------------------------------|
| `401`  | 没有带访问密钥,或密钥不正确                                      |
| `403`  | IP 不允许访问,或访问密钥属于其他站点                             |
| `413`  | 请求体超过大小限制                                               |
| `426`  | 用 HTTP 访问需要密钥的规则。不会跳转,密钥已经明文发出,应立即更换 |
| `429`  | 超过限流次数                                                     |

### 继承

每一层对一个插件有三种选择:

| 选择 | 保存的内容 | 效果 |
|------|------------|------|
| 继承 `INHERIT` | 没有记录 | 使用上级的设置。全局也没有设置时不启用 |
| 覆盖 `OVERRIDE` | 完整的配置 | 替换上级的配置,不合并字段 |
| 禁用 `DISABLED` | 禁用记录 | 不启用,也不再向上查找。下级仍然可以覆盖 |

全局只能覆盖或删除,不能禁用。例如全局限流每秒 100 次、每分钟 3000 次,站点只设置每秒 50 次:

| 规则 | 规则的设置 | 最终结果 | 来源 |
|------|------------|----------|------|
| `/api/` | 覆盖为每秒 10 次 | 每秒 10 次,不限每分钟 | `RULE` |
| `/orders/` | 继承 | 每秒 50 次,不限每分钟 | `SITE` |
| `/public/` | 禁用 | 不限流 | `RULE` |

删除站点的限流后,只有 `/orders/` 变为每秒 100 次、每分钟 3000 次。

管理员可以在全局设置上加 `"enforced": true` 强制下级使用这份配置,即使下级原来更严格。下级的设置保留,查询时标为 `overriddenByEnforced`,解除强制后恢复。IP 黑白名单的强制只针对全局黑名单,见下文。

### 设置插件

`{scope}` 是 `global`、`sites/{siteId}` 或 `sites/{siteId}/rules/{ruleId}`:

| 方法和路径 | 作用 |
|------------|------|
| `GET /api/v1/plugins`、`GET /api/v1/plugins/{name}/schema` | 可以使用的插件,以及配置的字段、取值范围和默认值 |
| `GET /api/v1/{scope}/plugins` | 这一层的设置,不包括继承来的 |
| `PUT /api/v1/{scope}/plugins/{name}` | 完整替换这一层的一个插件 |
| `DELETE /api/v1/{scope}/plugins/{name}` | 删除这一层的设置,恢复继承;全局表示取消默认值 |
| `GET /api/v1/sites/{siteId}/rules/{ruleId}/plugins/effective` | 规则最终生效的结果和来源 |
| `POST /api/v1/{scope}/plugins/{name}/preview` | 预览变化,不保存 |

```text
PUT /api/v1/sites/1/plugins/rate-limiting
{ "mode": "OVERRIDE", "config": { "second": 50 } }

PUT /api/v1/sites/1/rules/2/plugins/rate-limiting
{ "mode": "DISABLED" }
```

- `config` 只能填写插件的字段,不认识的字段和显式的 `null` 返回 `422`,`details` 里有 `plugin` 和 `field`。
- 提交与原来完全相同的设置时不重新下发;删除不存在的设置返回 `204`,也不下发。即使最终结果相同,从继承改为覆盖仍然会保存。
- `effective` 按数据库里的设置计算,不代表 Kong 的实时状态,是否已同步见系统状态。它还给出 `rateLimitBy`(限流按 `KEY` 还是 `IP` 计数)和 `httpRedirectStatus`(域名有证书时用 HTTP 访问得到 `426` 还是 `308`)。

对同一规则删除禁用后,`GET /api/v1/sites/1/rules/2/plugins/effective` 的 `data.plugins` 里限流是:

```json
{ "name": "rate-limiting", "mode": "INHERIT", "enabled": true, "source": "SITE", "enforced": false,
  "config": { "second": 50 } }
```

`mode` 是规则自己的选择,`enabled` 是最终是否启用,`source` 是生效的配置来自哪一层,各层都没有设置时为 `NONE`。

### 新建站点时一起设置

新建站点时,可以在站点和每条规则上用 `initialPlugins` 设置插件,与站点一起保存、一起下发:新路径第一次生效时就带着保护,不会先公开再补上。

```text
POST /api/v1/sites
{
  "name": "订单接口",
  "domains": ["api.example.com"],
  "initialPlugins": {
    "ip-restriction": { "mode": "OVERRIDE", "config": { "allow": ["203.0.113.0/24"] } }
  },
  "rules": [
    { "path": "/private/", "type": "PROXY", "upstream": "order-api",
      "initialPlugins": { "key-auth": { "mode": "OVERRIDE", "config": {} } } }
  ]
}
```

- 值与 `PUT` 插件的请求体相同,只接受 `OVERRIDE` 和 `DISABLED`,没有列出的插件继承上级。任何一项无效时,站点不会创建,也不会下发。
- 修改站点时传 `"preservePlugins": true`,站点和原有规则的插件保持不变,只有[对应后确定为新增](#规则编号)的规则可以带 `initialPlugins`。管理页面修改站点时应该这样做。
- 给已有的站点或规则传 `initialPlugins`、修改站点时传了 `initialPlugins` 却没有 `preservePlugins`,都返回 `422`。删除规则会一起删除它的插件设置。
- 传了 `preservePlugins: true` 时,如果一次修改会删除有插件设置的规则,同时又新增了没有 `initialPlugins` 的规则,返回 `409`,不保存。这通常是修改路径时忘了带 `ruleId`:规则会变成新规则,原来的访问密钥等保护随旧规则删除。改路径时带上 `ruleId`;确实是新规则时填写 `initialPlugins`,没有插件时填写 `{}`。`details` 里的 `removedRuleIds` 是会被删除的规则,`newPaths` 是新增的路径。
- 规则改了类型后,它这一层的插件不再适用时(例如有访问密钥的规则改为 `STATIC`)返回 `409`,先删除那项设置。

### 预览

```text
POST /api/v1/global/plugins/rate-limiting/preview
{ "mode": "OVERRIDE", "config": { "second": 100 }, "enforced": true }
```

请求体与设置相同,另外可以传 `{"mode":"INHERIT"}` 模拟删除。返回受影响的站点数 `affectedSiteCount`、规则数 `affectedRuleCount`、限制被放宽的规则数 `relaxedRuleCount` 和需要人工核对的规则数 `reviewRuleCount`;`changes` 最多列出 20 条规则的前后对比,放宽的在前,没有列全时 `truncated` 为 `true`。

- 关闭鉴权、关闭或提高限流、移除黑名单地址、增加白名单地址、允许新的跨域来源、提高请求大小上限,都算放宽。
- 白名单或黑名单同时有增加和删除时,网段之间可能互相包含,算作需要核对。
- 预览不加锁,保存时会重新校验。预览的结果不代表已经生效。

### 旧的访问控制字段

0.2.x 的站点字段 `ipAllow`、`ipDeny` 和规则字段 `requireKey`、`rateLimit` 仍然可以用,但它们只表示**对应那一层的覆盖**:

- 查询站点时,只显示站点这一层的 IP 名单、规则这一层的访问密钥和限流。继承来的和禁用的都显示为空、`false` 或不返回。所以原样提交回来不会把继承变成覆盖。
- 没有使用 `initialPlugins` 和 `preservePlugins` 时,修改站点按原来的全量语义处理这三项:有值时保存为覆盖,为空或没有传时删除这一层的覆盖、恢复继承,已有的禁用不变。其他插件和其他层级不受影响。
- 设置了全局默认值后,清空旧字段只是恢复继承,不等于关闭。依赖旧字段判断访问权限的调用方,要改为查询 `effective`。关闭某一层只能用插件接口的 `DISABLED`。
- 旧字段不能与 `initialPlugins`、`preservePlugins` 一起使用,否则返回 `422`。

### IP 黑白名单

插件名 `ip-restriction`,配置是 `allow` 和 `deny` 两个名单,填写 IP 或网段,支持 IPv4 和 IPv6。

- 每一层每个名单最多 200 项。全局只能设置不为空的 `deny`。
- `allow` 取最近一层填写了 `allow` 的设置:不填表示沿用上级的白名单,`[]` 表示清除上级的白名单。遇到禁用时没有白名单。
- `deny` 按全局、站点、规则的顺序合并,遇到禁用时停止,重复的地址只保留一次。全局黑名单强制时,即使规则禁用也保留它。
- `allow` 不为空时,只有名单里的 IP 可以访问。同时在两个名单里的 IP 不能访问。
- 普通用户查询生效结果和预览时,看不到全局黑名单的地址,只有条数 `globalDenyCount`。
- 判断的是直接连接 Kong 的 IP。网关前面还有 CDN 或其他代理时,看到的是代理的 IP,不要使用这个功能。
- 不影响证书签发。补斜杠的跳转(`/docs` 到 `/docs/`)也受规则最终的名单限制。

### 限流

插件名 `rate-limiting`,配置是 `second`、`minute`、`hour`。

- 至少设置一个,较长时间的次数不能小于较短时间的。
- 每条规则单独计数,同一条规则的多个域名共用计数。规则最终需要访问密钥时按密钥计数,否则按访客 IP 计数,同样不适合放在 CDN 后面使用。
- 计数保存在 Kong 的内存里,重启 Kong 后清零。修改站点时,保留[编号](#规则编号)的规则不会因为改名而清零。
- 全局限流也作用于静态规则。单页应用打开首页时一次加载很多文件,设置过低会返回 `429`。
- 响应头 `RateLimit-Limit`、`RateLimit-Remaining` 和 `RateLimit-Reset` 是剩余次数等信息。

### 访问密钥

插件名 `key-auth`,只能设置在站点和规则上,只用于 `PROXY` 规则,`config` 为 `{}`。为每个调用方创建一个密钥,完整的密钥只在创建时返回一次:

```text
POST /api/v1/sites/1/keys
{ "name": "手机客户端" }
```

调用方在请求头里带上它:

```text
curl https://api.example.com/api/orders -H "X-API-Key: gsk_…"
```

- 访问密钥只能访问所属的站点,不能调用管理 API。管理 API 的密钥(`gwk_` 开头)也不能用来访问站点。
- 继承来的鉴权与规则自己设置的相同。站点还没有密钥时也保持鉴权,所有请求都返回 401。
- 删除后立即失效。不支持过期时间。
- 后端看不到密钥。请求头 `X-Consumer-Username` 是 `site-站点编号-key-密钥编号`,可以用来区分调用方。其他规则的访客可以伪造这个请求头,不要在不需要密钥的规则里使用它。
- 还没有签发证书的域名也接受 HTTP,此时密钥会明文传输,应等证书状态变为 `ACTIVE` 后再使用。站点的 `forceHttps` 为 `false` 时,始终接受 HTTP。
- 写在网页里的密钥会被所有访客看到。跨域的网页要配合[跨域](#跨域)使用。

### 跨域

插件名 `cors`,允许指定来源的网页跨域访问:

```text
PUT /api/v1/sites/1/rules/2/plugins/cors
{ "mode": "OVERRIDE",
  "config": { "origins": ["https://app.example.com"], "methods": ["GET", "POST"],
              "headers": ["Content-Type", "X-API-Key"], "credentials": false, "maxAge": 600 } }
```

| 字段 | 说明 |
|------|------|
| `origins` | 必须填写。完整的来源,如 `https://app.example.com:8443`,不支持通配和正则。默认端口(`https` 的 443、`http` 的 80)会去掉,与浏览器发出的写法一致。允许全部来源时只填写 `*` |
| `methods` | 允许的方法,不填写时允许全部 |
| `headers` | 允许的请求头,不填写时允许预检请求里列出的全部请求头 |
| `exposedHeaders` | 允许网页读取的响应头 |
| `credentials` | 是否允许带上 cookie 等凭据。为 `true` 时 `origins` 不能是 `*` |
| `maxAge` | 浏览器缓存预检结果的秒数,0 到 86400 |

- 预检请求(带 `Origin` 和 `Access-Control-Request-Method` 的 `OPTIONS`)由网关直接应答,不转给后端,也不需要访问密钥。其他 `OPTIONS` 请求按正常流程处理。
- 跨域先于 IP 黑白名单处理:不允许访问的 IP 发出的预检请求同样会得到应答,之后的实际请求仍被拒绝。

### 请求大小限制

插件名 `request-size-limiting`,配置是 `allowedPayloadSize` 和单位 `sizeUnit`(`megabytes`、`kilobytes` 或 `bytes`,默认 `megabytes`)。请求体超过上限时返回 `413`。最大 1024 MB,需要更大时不要启用。只作用于业务站点,不影响管理 API 上传 zip。

## 用户和权限

|                          | 管理员(`ADMIN`)             | 普通用户(`USER`) |
|--------------------------|-----------------------------|------------------|
| 站点、证书、发布版本、访问密钥 | 全部                  | 只有自己的       |
| 插件                     | 全局、全部站点和规则,可以强制 | 自己站点和规则上的,看不到全局黑名单的地址 |
| 总览、全部站点的证书     | 整个网关                    | 只有自己的站点   |
| 搜索                     | 站点、后端和用户            | 自己的站点和后端,不包括用户 |
| 后端                     | 增、删、改、查              | 只能查看和使用   |
| API Key                  | 自己的,可以为他人创建、删除 | 自己的           |
| 用户、操作日志、系统状态 | 可以                        | 不可以           |

添加用户分两步,完整的密钥只在创建时显示一次:

```text
POST /api/v1/users
{ "name": "alice", "role": "USER" }

POST /api/v1/users/2/api-keys
{ "name": "笔记本电脑", "expiresAt": "2027-12-31T00:00:00Z" }
```

- `expiresAt` 不传时不过期。临时密钥不能创建比自己有效期更长的密钥。
- 停用用户:`PUT /api/v1/users/2`,内容为 `{ "role": "USER", "enabled": false }`。他的全部密钥立即失效,站点继续运行。
- 转交站点:管理员修改站点时加上 `"owner": "用户名"`。名下没有站点的用户才能删除。
- 内置管理员 `admin` 不能停用或降级。更换它的密钥时,修改 `.env` 里的 `GATEWAY_ADMIN_KEY`,再运行一次安装或启动脚本(`./deploy/dev/install.sh` 或 `start.sh`)。
- 操作日志记录所有修改操作,包括被拒绝的,不记录密钥。升级前已有的站点归 `admin` 所有。

## 接口列表

| 方法和路径                                                                 | 作用                                                          |
|----------------------------------------------------------------------------|---------------------------------------------------------------|
| `GET` `POST /api/v1/upstreams`,`GET` `PUT` `DELETE /api/v1/upstreams/{id}` | 管理后端                                                      |
| `GET` `POST /api/v1/sites`,`GET` `PUT` `DELETE /api/v1/sites/{id}`         | 管理站点,列表可以用 `?externalRef=` 查询                       |
| `POST /api/v1/sites/{id}/domains`,`DELETE /api/v1/sites/{id}/domains/{域名}` | 增加、移除域名                                              |
| `POST /api/v1/sites/{id}/domains/move`                                     | 把域名移到另一个站点                                          |
| `GET` `POST /api/v1/sites/{id}/releases`                                   | 版本列表、上传 zip 并发布                                     |
| `POST /api/v1/sites/{id}/releases/{版本号}/activate`                       | 切换到指定版本                                                |
| `GET /api/v1/sites/{id}/certificates`                                      | 证书状态、到期时间、失败原因                                  |
| `POST /api/v1/sites/{id}/certificates/retry`                               | 立即重试站点全部失败的证书                                    |
| `POST /api/v1/sites/{id}/certificates/{域名}/retry`                        | 立即重试一个域名的证书                                        |
| `GET` `POST /api/v1/sites/{id}/keys`,`DELETE /api/v1/sites/{id}/keys/{密钥编号}` | 管理站点的访问密钥                                  |
| `GET /api/v1/plugins`,`GET /api/v1/plugins/{name}/schema`                 | 可以使用的插件和表单定义                                      |
| `GET /api/v1/{scope}/plugins`,`PUT` `DELETE /api/v1/{scope}/plugins/{name}` | 各层的插件设置,`{scope}` 见[访问控制](#设置插件),`global` 只有管理员能用 |
| `POST /api/v1/{scope}/plugins/{name}/preview`                              | 预览插件设置的变化                                            |
| `GET /api/v1/sites/{id}/rules/{ruleId}/plugins/effective`                  | 规则最终生效的插件                                            |
| `GET /api/v1/overview`                                                     | 站点、域名、后端和证书的数量                                  |
| `GET /api/v1/certificates?state=&attention=&q=&limit=100&before={id}`      | 全部站点的证书,新绑定的域名在前                              |
| `GET /api/v1/search?q=&limit=5`                                            | 按关键字搜索站点、后端和用户(用户只有管理员能搜索)            |
| `GET /api/v1/me`                                                           | 当前用户                                                      |
| `GET` `POST /api/v1/api-keys`,`DELETE /api/v1/api-keys/{id}`               | 管理自己的密钥                                                |
| `GET` `POST /api/v1/users`,`GET` `PUT` `DELETE /api/v1/users/{id}`         | 管理用户(管理员)                                              |
| `GET` `POST /api/v1/users/{id}/api-keys`                                   | 查看用户的密钥、为用户创建密钥(管理员)                        |
| `GET /api/v1/audit-logs?limit=100&before={id}`                             | 操作日志,新的在前(管理员)                                     |
| `GET /api/v1/system/status`                                                | Kong 能否连接、配置是否一致、证书签发和管理域名的状态(管理员) |
| `POST /api/v1/system/certificate/retry`                                    | 立即重试管理域名的证书(管理员)                                |

### 状态码

| 状态码 | 含义                                           |
|--------|------------------------------------------------|
| `400`  | JSON 格式错误、有不认识的字段,或缺少必填的参数 |
| `401`  | 密钥缺失、错误、已过期,或用户已停用            |
| `403`  | 需要管理员权限                                 |
| `404`  | 不存在,或是他人的站点                          |
| `409`  | 与当前状态冲突,如域名已被占用、后端正在使用、规则改类型后插件不再适用、修改站点会丢失规则的插件设置 |
| `413`  | 上传的 zip 过大                                |
| `422`  | 内容不合法(包括 zip 的内容和插件的配置),生成的 Kong 配置过大,或 Kong 校验未通过 |
| `500`  | 内部错误。用返回的 `traceId` 查 manager 日志   |
| `503`  | Kong 未响应,修改已回滚;或等待其他修改超过 30 秒,修改没有执行。都可以稍后重试 |

每个响应都带有 `X-Trace-Id`,用法见[日志](operations.md#日志)。

### 错误码

| `errorCode`              | 状态码       | 含义                                         | `details`                                          |
|--------------------------|--------------|----------------------------------------------|----------------------------------------------------|
| `DOMAIN_CONFLICT`        | `409`        | 域名已被占用,或保留给管理 API                | `domains`:冲突的域名                               |
| `DOMAIN_INVALID`         | `422`        | 域名格式不正确                               | `domains`:有问题的域名                             |
| `DOMAIN_LIMIT_EXCEEDED`  | `422`        | 超过单个站点的域名上限                       | `limit`、`count`                                   |
| `DOMAIN_NOT_FOUND`       | `404`        | 域名不在这个站点里                           | `domains`:这些域名                                 |
| `SITE_NOT_FOUND`         | `404`        | 站点不存在,或是他人的站点                   |                                                    |
| `UPSTREAM_NOT_FOUND`     | `422`        | 规则里的后端不存在                           | `upstream`                                         |
| `EXTERNAL_REF_CONFLICT`  | `409`        | `externalRef` 重复                           | `siteId`、`externalRef`                            |
| `RETRY_COOLDOWN`         | `409`        | 证书还不能重试                               | `retryAt`                                          |
| `NO_FAILED_CERTIFICATE`  | `409`        | 没有失败的证书                               |                                                    |
| `PACKAGE_TOO_LARGE`      | `413` `422`  | zip 过大(413),解压后过大或文件过多(422)    | `maxUploadBytes`、`maxExtractedBytes` 或 `maxFiles` |
| `PACKAGE_INVALID`        | `422`        | zip 损坏、没有 `index.html`、含有不允许的路径 |                                                    |
| `STATIC_RULE_REQUIRED`   | `409`        | 站点没有 `STATIC` 规则,不能上传             |                                                    |
| `RELEASE_NOT_FOUND`      | `404`        | 版本不存在                                   |                                                    |
| `KONG_REJECTED`          | `422`        | Kong 校验未通过,修改已回滚                  |                                                    |
| `KONG_UNAVAILABLE`       | `503`        | Kong 未响应,修改已回滚,可以重试            |                                                    |
| `CHANGE_QUEUE_TIMEOUT`   | `503`        | 修改依次执行,等待其他修改超过 30 秒,这次修改没有执行,可以重试 | `maxWaitSeconds`:等待的上限               |

没有单独错误码的情况使用通用的 `VALIDATION_FAILED`(422)、`CONFLICT`(409)、`BAD_REQUEST`、`UNAUTHORIZED`、`FORBIDDEN`、`NOT_FOUND`、`METHOD_NOT_ALLOWED`、`UNSUPPORTED_MEDIA_TYPE` 和 `INTERNAL_ERROR`。以后可能增加新的错误码。

## 上限和默认值

| 项目                     | 默认值                       | `.env` 里的设置         |
|--------------------------|------------------------------|-------------------------|
| 单个站点的域名数         | 1000,最大可设为 10000       | `SITE_MAX_DOMAINS`      |
| 单次增加或移动的域名数   | 1000                         | 不能调整                |
| zip 大小                 | 200 MB                       | `RELEASE_MAX_UPLOAD`    |
| 解压后的总大小           | 1 GB                         | `RELEASE_MAX_EXTRACTED` |
| 文件数(目录数相同)     | 20000                        | `RELEASE_MAX_FILES`     |
| 保留的版本数             | 5                            | `RELEASE_KEEP`          |
| 证书手动重试的间隔       | 15 分钟,每个域名单独计算    | 不能调整                |
| 移除域名后证书的保留时间 | 7 天                         | `CERTIFICATE_RETENTION` |
| 转发的读超时             | 60 秒,WebSocket 为 3600 秒  | 规则的 `readTimeout`,1 到 3600 |
| IP 黑白名单              | 每一层每个名单 200 项,合并后的黑名单最多 600 项 | 不能调整 |
| 跨域的来源、请求头       | 各 50 项                     | 不能调整                |
| 请求大小限制的上限       | 最大 1024 MB                 | 不能调整                |
| 提交给 Kong 的配置       | 64 MiB(包含 YAML 的 JSON 请求体),超过时修改不保存 | 不能调整 |
| 修改排队等待             | 30 秒,超过时返回 503,修改不执行 | 不能调整 |
