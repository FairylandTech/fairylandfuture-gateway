# Kong 插件注册与配置继承设计

**方案 C 已在 0.3.0 实现,用法见 [API 使用说明](../api.md#访问控制)。** 尚未完成第 8 节的真实环境验收,CORS 和请求大小限制还没有在真实的 `kong:3.9.5` 上验证。实现与本文的差别:

- 修改站点时 `ruleId` 重复或不属于该站点,返回 `422 VALIDATION_FAILED`,`details` 带 `ruleId`。
- 修改站点传 `preservePlugins: true` 时,如果会删除有插件设置的规则,新增的规则又没有填写 `initialPlugins`,返回 `409 CONFLICT`。避免漏传 `ruleId` 改路径时,新路径失去原来的保护。
- 管理页面在单独部署的前端仓库实现,manager 只提供第 5 节的接口。
- 有效配置的查询结果另外给出 `rateLimitBy` 和 `httpRedirectStatus`,预览的每条规则也给出它们的前后值。
- 第 7 节的插件数据转换(阶段 2)已经删除,暂不支持带着 0.2.x 的访问控制升级。启动时发现这样的设置就停止启动,不会按没有保护的配置下发。新的数据库不再创建旧列和 `site_ip_rules`。
- 迁移在全部 Spring 单例创建之后、管理 API 开始监听和定时任务开始之前执行,所以迁移和启动检查完成前不会有任何下发。

管理员可以为这套网关的业务站点设置默认插件,站点所有者可以为站点或某条路径设置例外。
manager 负责计算每条规则最终使用的配置,Kong 负责执行。保留 Postgres 作为唯一数据源,继续使用 `kong:3.9.5` 开源版、DB-less 模式和整份配置下发。

## 1. 为什么由 manager 计算继承

现在 `SiteDomain` 保存 IP 黑白名单,`SiteRule` 保存限流和密钥鉴权设置。
`KongConfigRenderer.plugins()` 把它们转换成 `ip-restriction`、`rate-limiting`、`key-auth` 和 `acl`。
每增加一种插件,都要考虑是否修改站点表、规则表、站点接口和管理页面。

Kong 按匹配的作用域选择同名插件配置,不会把多层配置逐字段合并,也没有本项目的“站点”实体。
一条业务规则通常对应一个 Kong Service,每个域名各有一条 Route。静态路径还可能生成一个补斜杠的跳转 Service。
把站点插件直接放到某一个 Service 会漏掉其他路径。把网关默认插件写到 Kong 顶层又会影响管理接口和证书验证。

因此只在数据库里保存用户明确设置的内容,不把上级默认值复制到下级。发布时按规则解析,把结果写到对应的业务 Service。
**全局只覆盖本套网关里的业务站点。** 不开放原始 `kong.yml`、任意插件安装或 Kong Admin API。
首期不增加域名、Consumer 或跨网关的继承层级。

### 未采用的做法

| 做法 | 不采用的原因 |
|---|---|
| 继续给 `sites`、`site_rules` 加列 | 每种插件都要改表、接口和页面,也无法表达全局默认值 |
| 直接使用 Kong 的作用域(全局、Service、Route 插件) | Kong 不逐字段合并,也没有“站点”。Kong 的全局插件会影响管理接口和证书验证 |
| 开放原始的 Kong 插件配置 | 能绕过访问密钥的站点隔离。一处写错会让整份配置被 Kong 拒绝,所有站点都无法修改 |

## 2. 继承规则

每个插件独立计算。路径之间没有父子关系,例如 `/api/orders` 不继承 `/api` 的插件,两条规则都直接继承站点。
下表说明普通插件在没有全局强制策略时的行为。`ip-restriction` 按[两个名单各自的规则](#ip-限制的合并方式)计算。

| 当前层设置 | 存储方式 | 行为 |
|---|---|---|
| 继承 `INHERIT` | 无记录 | 继续查找上级,全局也没有配置时不启用 |
| 覆盖 `OVERRIDE` | 保存完整的业务配置 | 替换上级同名配置,不合并对象或数组 |
| 禁用 `DISABLED` | 保存禁用记录,`config` 为 SQL `NULL` | 停止向上查找,不生成插件 |

全局只允许 `OVERRIDE` 或删除。删除站点或规则记录表示恢复继承,删除全局记录表示取消默认值。站点禁用后,规则仍可显式覆盖并重新启用。
插件定义中的默认值只用于填写和校验本次覆盖,不会自动启用插件。

以限流为例,假设全局设置每秒 100 次、每分钟 3000 次,站点只设置每秒 50 次。

| 路径规则 | 规则设置 | 最终结果 | 来源 |
|---|---|---|---|
| `/api/` | 覆盖为每秒 10 次 | 每秒 10 次,无分钟上限 | `RULE` |
| `/orders/` | 继承 | 每秒 50 次,无分钟上限 | `SITE` |
| `/public/` | 禁用 | 不限流 | `RULE` |

删除站点限流后,只有 `/orders/` 变为每秒 100 次、每分钟 3000 次。删除 `/public/` 的禁用记录后,它也继承全局限流。
**每条规则继承限额并独立计数。** 同一条规则的多个域名共用计数器,不为每个域名重复挂载插件。站点总额度是另一项需求。

### IP 限制的合并方式

`ip-restriction` 分开计算两个名单,使站点白名单和全局黑名单能同时生效。

- 全局只能设置非空的 `deny`。各层沿用[站点接口的上限](../api.md#ip-黑白名单),每个名单在去重前最多 200 项。
- `allow` 从规则向站点查找,取第一条显式填写该字段的覆盖。省略表示继承,`[]` 表示清除上级白名单限制。遇到 `DISABLED` 或查到顶层仍未填写时,白名单为空。
- `deny` 从规则向上累加,遇到 `DISABLED` 时停止。省略或传 `[]` 都表示本层不追加地址。按全局、站点、规则的顺序合并,保留各层原始顺序,重复地址只输出第一次出现的那一项。合并后最多 600 项。
- 全局强制时,即使遇到 `DISABLED` 也保留全局 `deny`。下级仍可追加 `deny`、设置 `allow`。例如站点禁用后,规则自己追加的地址和全局强制地址都生效。
- 合并后两个名单都为空时不生成插件。同时命中两个名单的 IP 不能访问。

本层配置用 `IpRestrictionConfig` 保存,复用现有 IP 和网段校验。请求解析、写入 JSONB、读回、返回本层配置和表单回填都要保留 `allow` 是否出现。
插件接口拒绝显式的 `allow: null` 或 `deny: null`。现有 `IpAccess.parse()` 会把缺失名单转为空列表,因此只在继承计算完成后才把最终名单转换为 `IpAccess`。

下表假设全局 `deny` 为 `198.51.100.0/24`,站点 `allow` 为 `203.0.113.0/24`、`deny` 为 `203.0.113.9`。

| 规则设置 | 最终 `allow` | 最终 `deny` |
|---|---|---|
| 继承 | `203.0.113.0/24` | `198.51.100.0/24`、`203.0.113.9` |
| 覆盖为 `{"deny": ["192.0.2.1"]}` | `203.0.113.0/24`(继承) | `198.51.100.0/24`、`203.0.113.9`、`192.0.2.1` |
| 覆盖为 `{"allow": [], "deny": ["192.0.2.1"]}` | 空 | `198.51.100.0/24`、`203.0.113.9`、`192.0.2.1` |
| 禁用 | 空 | 仅在全局强制时保留 `198.51.100.0/24`,否则为空 |

### 强制策略与解析顺序

只有管理员能在全局配置上设置 `enforced: true`。除上一节的 `ip-restriction` 外,强制表示直接使用指定的整份配置,即使下级原有限制更严格。
例如强制每秒 100 次会替换原来每秒 10 次的规则,管理页面必须在提交前提示这类变化。

1. 根据插件定义判断是否适用于当前规则类型。不适用的上级配置不参与计算,直接给不适用的规则写配置返回 `422`。
2. `ip-restriction` 按上一节合并并记录各字段来源,直接进入第 4 步。其他插件有适用的全局强制配置时直接采用,下级记录仍可编辑,查询时标为被强制覆盖。
   仅修改被覆盖的记录时可以跳过下发。解除强制后重新计算,这些记录恢复生效。
3. 其余情况按 `RULE → SITE → GLOBAL` 查找第一条记录,包括禁用记录。没有记录时返回未启用、来源 `NONE`。
4. 所有插件选定后再计算依赖和派生参数。任何冲突或无效配置都拒绝整次变更,不静默跳过,不回退到上级。

预览、实际发布、启动恢复和定时校准必须使用同一个 `PluginResolver`。解析结果包含插件名、生效状态、来源、是否强制和生效配置,不回写成下级记录。

## 3. 插件注册与渲染

插件定义写在代码里,随 manager 版本发布,不存数据库。每个定义声明业务名称、展示名称、默认值、可用层级、适用规则类型和权限,
并对应一个配置值对象,由它校验字段和取值,如 `RateLimit` 和 `IpRestrictionConfig`。`/plugins/{name}/schema` 返回的表单定义也由代码生成。

`KongConfigRenderer` 为每个插件单独写转换代码,把值对象转换成 Kong 的配置。JSONB 不保留对象字段的顺序,
读回的数字也可能从 `50` 变成 `50.0`,原样输出会改变 YAML 的 MD5 而重复下发,甚至被 Kong 拒绝。插件多到值得通用化时再考虑。
新增插件不需要给 `sites` 或 `site_rules` 增加业务列。

| 业务插件 | 可用层级 | 适用规则 | 用户可配置内容 | manager 负责的内容 |
|---|---|---|---|---|
| `ip-restriction` | 全局(只有 `deny`)、站点、规则 | `PROXY`、`STATIC` | `allow`、`deny` | 按[合并方式](#ip-限制的合并方式)计算,跳转服务也应用最终 IP 限制 |
| `key-auth` | 站点、规则 | 仅 `PROXY` | 启用时传 `{}` | 固定 `X-API-Key`、禁止查询参数、隐藏凭据,同时生成站点专属 `acl` |
| `rate-limiting` | 全局、站点、规则 | `PROXY`、`STATIC` | `second`、`minute`、`hour` | 复用 `RateLimit` 校验,固定 `policy=local`,按最终鉴权状态选择计数方式 |
| `cors` | 全局、站点、规则 | `PROXY`、`STATIC` | 允许的来源、方法和请求头等 | 校验来源与凭据选项,验证与鉴权组合时的预检行为 |
| `request-size-limiting` | 全局、站点、规则 | `PROXY`、`STATIC` | 请求体大小上限 | 限制单位和取值范围,不影响管理 API 上传 |

前三项先迁移现有能力,后两项在目标镜像上验证后开放。`acl` 是 `key-auth` 的内部依赖,禁止单独编辑。

- `key-auth` 只开放站点和规则层级。访问密钥按站点分组,全局启用会让还没有密钥的站点全部返回 `401`。
- manager 固定 `preflight_continue=false`,不开放该字段。`cors` 先于 `key-auth` 执行,直接应答同时带有 `Origin` 和 `Access-Control-Request-Method` 的 `OPTIONS` 预检请求。其他 `OPTIONS` 仍按正常流程处理,见 [Kong 3.9.5 的预检判断](https://github.com/Kong/kong/blob/3.9.5/kong/plugins/cors/handler.lua#L179-L195)。开放 `cors` 时同步更新 [API 使用说明](../api.md#访问密钥)。
- `cors` 也先于 `ip-restriction` 执行(优先级 2000 高于 990)。不允许访问的 IP 发出的预检请求同样会得到应答,之后的实际请求仍被拒绝。开放前确认可以接受,并写入 API 使用说明。

后续按需引入请求改写、响应改写和监控等插件,逐个确认开源镜像支持、DB-less 兼容性、权限和作用域,不自动开放 Kong 已安装的全部插件。

渲染时还要保持以下行为。

- 继承来的鉴权与本地鉴权完全相同。访问密钥仍由站点密钥接口管理,每个密钥对应一个 Consumer,只允许所属站点的组。没有密钥时不自动关闭鉴权。
- 限流按最终鉴权状态选择 `consumer` 或 `ip`。已签发证书且强制 HTTPS 时,需要密钥的规则对 HTTP 返回 `426`,其他规则返回 `308`。不能只改 `plugins()` 而遗漏 `route()`。
- 补斜杠跳转 Service 只继承 IP 限制,不重复计入业务限流。`acme-challenge` 和 `admin-api` 保留独立配置,管理域名原有 IP 白名单不变。
- 同一 Service 上同名插件最多生成一次。固定插件和对象字段的输出顺序,保留有业务含义的数组顺序。相同数据必须产生逐字节相同的 YAML,避免 MD5 比对触发重复下发。输出顺序不代表 Kong 的插件执行顺序。

## 4. 数据模型

沿用 [schema.sql](../../gateway-infrastructure/src/main/resources/schema.sql) 的公共字段 `id`、`enabled`、`created_at`、`updated_at`。
`plugin_configs.enabled` 按项目惯例预留,不作为第二个继承开关。

| 表 | 主要字段 | 用途 |
|---|---|---|
| `plugin_configs` | `plugin_name`、`scope_type`、`site_id`、`rule_id`、`mode`、`config` JSONB、`enforced` | 只存本层显式设置,不存派生字段、凭据或渲染后的 YAML。`config` 是值对象转换成的 JSON |
| `gateway_migrations` | `version` 唯一 | 每个已提交的 Java 迁移步骤一条记录,用于区分规则约束升级和插件数据转换 |

插件目录只在代码里,数据库不保存,也就不需要启动时同步两边,或处理“停用定义”。
启动时检查 `plugin_configs` 的每条记录。插件名没有注册、层级不允许,或配置不能转换成值对象时,拒绝启动,日志写明站点、规则和插件名。
不跳过这条记录,否则已生效的策略会悄悄消失。Kong 继续使用现有的 `kong.yml`,网站不受影响。
以后的版本移除某个插件时,必须同时提供迁移。

### 配置约束

| `scope_type` | `site_id` | `rule_id` | 唯一键(按层级建部分唯一索引) |
|---|---|---|---|
| `GLOBAL` | 空 | 空 | `plugin_name` |
| `SITE` | 必填 | 空 | `site_id, plugin_name` |
| `RULE` | 必填 | 必填 | `site_id, rule_id, plugin_name` |

`plugin_name` 是普通文本,由启动检查和写入时的校验保证已注册。`site_id` 引用 `sites.id`。建 `plugin_configs` 前,先为 `site_rules(site_id, id)` 建不可延迟的唯一索引,供 `(site_id, rule_id)` 复合外键引用,保证规则属于指定站点。
删除站点或规则时级联删除相应配置。`CHECK` 约束层级与外键组合,只允许全局强制。`OVERRIDE` 要求 `config IS NOT NULL` 且 `jsonb_typeof(config) = 'object'`,`DISABLED` 要求 `config IS NULL`。
只有已经注册、通过字段和业务校验的对象才能写入,拒绝未知字段和系统管理的字段。

### 先稳定规则 ID

当前 `SiteRepositoryImpl.update()` 会删除站点的全部规则再插入。直接关联 `rule_id` 会导致修改站点名称也删除插件配置。
迁移前先把规则保存改为增量更新。

1. 在领域对象、站点响应和管理页面保留 `site_rules.id`,接口字段为 `ruleId`。新建站点时不接受客户端指定的规则 ID。
2. 更新时在变更锁内分两遍匹配。第一遍处理所有带 `ruleId` 的项,校验归属和重复引用,无效 ID 不回退到路径匹配。第二遍只用尚未匹配的旧规则,按完全相同的 `path` 匹配无 ID 的项。每条旧规则最多匹配一次,`/api` 和 `/api/` 分开处理。
3. 未匹配的旧规则删除,未匹配的无 ID 项由数据库分配新 ID。带 ID 改路径或交换路径时,插件随 ID 保留。修改规则类型时若本层插件不再适用,返回 `409`。
4. 修改 `stripsPrefix()`。静态规则更新后仍为静态时,若未传 `stripPrefix`,沿用匹配到的旧值,带 ID 改路径也一样。新静态规则默认 `true`。为兼容旧客户端,无 ID 且只增删末尾斜杠时,若只剩一条对应的未匹配静态规则,仅沿用它的 `stripPrefix`,不沿用其 ID 和插件。
5. 在同一事务中删除已移除的规则、原地更新保留项、插入新增项。更新 SQL 必须显式清空失效的可空字段,包括转为 `STATIC` 时的 `upstream_id`、`read_timeout`,以及阶段 1 取消限流时的 `limit_second`、`limit_minute`、`limit_hour`。

例如旧规则 `7` 的路径为 `/a`。一次 PUT 先列出无 ID 的 `/a`,再把规则 `7` 改到 `/b`。第一遍已匹配规则 `7`,所以 `/a` 获得新 ID,`/b` 保留原插件。交换提交顺序时匹配结果相同。

交换顺序或路径时会短暂违反 `(site_id, position)` 和 `(site_id, path)` 的唯一约束。由 [Java 启动迁移](#存量数据)在事务内把这两项改为 `DEFERRABLE INITIALLY DEFERRED`。
在 Postgres 17 上先查 `pg_constraint.condeferrable` 和 `condeferred`,仅删除并重建不符合目标的约束,避免每次启动锁表重建索引。复合外键引用的 `(site_id, id)` 保持不可延迟。前两项不能作为 `ON CONFLICT` 的判断依据。

所有变更在 `ConfigPublisher.change()` 中完成写入后、调用 `proxy.apply()` 前统一执行 `SET CONSTRAINTS ALL IMMEDIATE`,让约束冲突在下发前报错。若等到提交时才发现冲突,Kong 可能已加载新配置。

业务服务名从 `site-{站点}-{序号}` 改为 `site-{站点}-r{规则ID}`,跳转服务和对应路由沿用同一前缀。升级时业务服务改名一次,限流计数清零一次。以后调序保持服务名不变。

## 5. 接口与管理页面

以下路径相对于 `/api/v1`,沿用现有 API Key、[响应格式](../api.md#返回格式)和操作日志。`{scope}` 代表 `global`、`sites/{siteId}` 或 `sites/{siteId}/rules/{ruleId}`。

| 方法 | 路径 | 行为 |
|---|---|---|
| GET | `/plugins`、`/plugins/{name}/schema` | 查询当前用户可用的插件及表单定义 |
| GET | `/{scope}/plugins` | 查询本层显式记录,标出被强制策略覆盖的记录。IP 限制单独标明全局黑名单是否强制 |
| PUT | `/{scope}/plugins/{name}` | 完整替换一条记录,返回保存后的记录 |
| DELETE | `/{scope}/plugins/{name}` | 删除本层记录,返回 `204`,重复删除无须重新发布 |
| GET | `/sites/{siteId}/rules/{ruleId}/plugins/effective` | 查询数据库期望的最终配置及来源,不代表 Kong 实时状态 |
| POST | `/{scope}/plugins/{name}/preview` | 预览覆盖、禁用或恢复继承对各规则的影响,不保存、不下发 |

### 站点和规则的初始插件

新建站点的 `POST /sites` 可在站点和各条规则上填写 `initialPlugins`。修改站点的 `PUT /sites/{siteId}` 传 `preservePlugins: true` 时,可在[匹配后确定为新增的规则](#先稳定规则-id)上填写该字段。已有站点和已匹配的规则用独立插件接口编辑配置。

`initialPlugins` 以插件名为键,值与单条插件 PUT 的请求体相同,只接受 `OVERRIDE` 和 `DISABLED`,未列出的插件默认继承。以下请求创建站点时限制来源,并要求 `/private/` 使用访问密钥。

```json
{
  "name": "订单接口",
  "domains": ["api.example.com"],
  "initialPlugins": {
    "ip-restriction": {
      "mode": "OVERRIDE",
      "config": { "allow": ["203.0.113.0/24"] }
    }
  },
  "rules": [
    {
      "path": "/private/",
      "type": "PROXY",
      "upstream": "order-api",
      "initialPlugins": {
        "key-auth": { "mode": "OVERRIDE", "config": {} }
      }
    }
  ]
}
```

在一次 `ConfigPublisher.change()` 内校验权限、保存站点和规则、用数据库返回的 ID 写入初始插件,最后统一解析并下发一次。
**包含新路径的第一份配置就必须带上指定的保护。** 示例中的 `key-auth` 和站点专属 `acl` 同时生效,尚未创建密钥时也保持鉴权。禁止先发布路径再由页面补发插件请求。

任一插件校验失败时整次回滚,不向 Kong 发请求。给已有对象传 `initialPlugins`、PUT 漏传 `preservePlugins: true` 却提供初始插件,或在同一请求中混用初始插件和旧插件字段,均返回 `422`。下发失败按[发布链路](#6-发布链路与分层)处理。

### 单条插件与生效结果

例如用 `PUT /sites/1/plugins/rate-limiting` 设置站点限流。

```json
{
  "mode": "OVERRIDE",
  "config": { "second": 50 }
}
```

`PUT /sites/1/rules/2/plugins/rate-limiting` 提交 `{"mode":"DISABLED"}` 可单独关闭该规则的限流。
对同一地址执行 `DELETE` 恢复继承后,`GET /sites/1/rules/2/plugins/effective` 返回的 `data` 包含以下限流配置。

```json
{
  "plugins": [
    {
      "name": "rate-limiting",
      "mode": "INHERIT",
      "enabled": true,
      "source": "SITE",
      "enforced": false,
      "config": { "second": 50 }
    }
  ]
}
```

`mode` 表示当前规则的选择,`enabled` 表示最终是否启用。整份覆盖的插件用 `source` 和 `enforced` 表示来源与强制状态。若站点禁用限流且规则继承,则 `mode=INHERIT`、`source=SITE`、`enabled=false`,不返回 `config`。

`ip-restriction` 用 `sources` 和 `enforcedFields` 分别说明两个名单。沿用[合并示例](#ip-限制的合并方式)中规则只追加 `deny` 的情形,若管理员强制全局黑名单,普通用户在 `effective` 中看到以下条目。

```json
{
  "name": "ip-restriction",
  "mode": "OVERRIDE",
  "enabled": true,
  "sources": { "allow": "SITE", "deny": ["GLOBAL", "SITE", "RULE"] },
  "enforcedFields": ["deny"],
  "globalDenyCount": 1,
  "config": {
    "allow": ["203.0.113.0/24"],
    "deny": ["203.0.113.9", "192.0.2.1"]
  }
}
```

- `sources.allow` 记录决定白名单的层级,包括显式 `[]` 或禁用所在的层级。没有设置时为 `NONE`。
- `sources.deny` 列出参与合并且提供非空名单的层级,按合并顺序排列,跨层去重不改变来源。没有名单时为 `[]`。
- `enforcedFields` 仅在全局黑名单强制时为 `["deny"]`,其他情况为 `[]`。强制只约束全局部分。即使规则 `mode=DISABLED`,只要仍有强制地址,`enabled` 就是 `true`。
- `globalDenyCount` 表示参与计算的全局名单条数,不参与时为 0。管理员看到合并后的完整名单,普通用户只看到站点和规则可见的部分。

### 变更预览

预览接受与插件 PUT 相同的请求体,另允许 `{"mode":"INHERIT"}` 模拟删除。基于同一份只读快照比较变更前后的生效结果,包括鉴权变化引起的限流计数方式和 HTTP 响应变化。预览不持有变更锁,保存时在锁内重新校验。

先统计全部受影响的站点数 `affectedSiteCount`、规则数 `affectedRuleCount` 和限制放宽的规则数 `relaxedRuleCount`,每项统计内按站点或规则去重。关闭鉴权、移除限制或提高某个周期的限额都要提示。对白名单网段替换等无法确定是否放宽的变更,用 `reviewRuleCount` 汇总需人工核对的规则数。
`changes` 最多返回 20 条规则的前后差异,优先列出放宽限制和需核对的规则。未列全时 `truncated=true`。管理页面根据全量汇总提示风险,即使相关规则未出现在前 20 条中也要提示。

### 权限与错误

- 全局配置和强制策略只允许管理员管理。`AccessInterceptor` 默认拒绝,`global/plugins` 不加入 `allowed()` 即可。
  目录和表单定义 `/plugins`、`/plugins/{name}/schema` 要加入 `allowed()`,否则普通用户得到 `403`。
- `AccessInterceptor` 对 `sites/{siteId}/` 下的全部接口只检查站点所有者,没有按插件或字段区分的权限。
  `PluginApplicationService` 在变更锁内检查插件定义声明的权限,同时再次核对站点所有者和规则归属。初始插件、旧接口和后续模板应用复用同一检查。查询和预览在只读快照中检查访问权限。
- 普通用户查询 `effective` 和预览时,全局黑名单只返回条数、来源和强制状态。可见的 `deny` 单独对站点和规则名单去重,预览前后均按此规则处理。其他全局插件的配置(如限流次数)照常返回。
- 他人站点和不存在的站点均返回 `404 SITE_NOT_FOUND`,规则不存在或不属于该站点返回 `404 NOT_FOUND`。权限不足返回 `403 FORBIDDEN`。
- 修改规则类型与本层插件冲突时返回 `409 CONFLICT`。参数、层级或组合不合法返回 `422 VALIDATION_FAILED`。`details` 标明插件和字段,不回显敏感值。
- 审计记录操作者、目标层级、站点和规则编号、插件名、操作及结果。目录、预览、错误和日志不得包含访问密钥、凭据或完整 `kong.yml`。

### 管理页面

在单独部署的管理前端里实现,manager 只提供上面的接口。管理员从“插件管理”查看目录、编辑全局默认值和强制策略。
站点与规则详情增加“插件配置”,按定义生成表单,并排显示本层选择、最终结果和来源。继承时不把上级值写入本层表单。“恢复继承”和“禁用”是两个独立操作。
被整份强制覆盖的本层设置照常可以编辑,标明解除强制后恢复。IP 白名单区分“继承”“清空”和“指定名单”,黑名单单独显示全局强制条数,本层追加的地址仍可编辑。
全局变更提交前展示预览,特别提示原有限制被放宽的情况。在站点或规则上启用鉴权时,若站点尚无密钥,提交前提示。
全局限流同样作用于静态规则。页面应提示静态规则按访客 IP 和规则计数,单页应用首屏一次加载大量资源时可能触发 `429`。

## 6. 发布链路与分层

```mermaid
flowchart TD
    change["插件或站点变更"] --> lock["ConfigPublisher.change<br/>事务和变更锁"]
    lock --> save["校验权限并保存本次变更<br/>含新增规则的初始插件"]
    save --> check["立即检查延迟约束"]
    check --> snapshot["批量读取配置快照"]
    snapshot --> resolve["PluginResolver<br/>计算每条规则的生效配置"]
    resolve --> render["KongConfigRenderer<br/>生成完整 YAML"]
    render --> size["检查完整 JSON 请求体大小"]
    size -->|超限| rollback["回滚数据库事务"]
    size -->|通过| kong["Kong 加载"]
    kong -->|接受| file["更新 kong.yml 后提交事务"]
    kong -->|拒绝或超时| rollback
```

| 位置 | 变更 |
|---|---|
| `interfaces/rest` | `PluginController`、请求和响应对象、Swagger 说明,通过应用层契约调用 |
| `application/service` | `PluginApplicationService` 编排权限、预览、保存和审计 |
| `application/publish` | `ConfigPublisher.snapshot()` 批量加载插件配置,避免逐规则查询 |
| `domain/model/plugin`、`domain/service` | 插件定义、配置值对象和 `PluginResolver`,只依赖 JDK 和 `common` 包,不依赖 Kong、JSON 库或数据库 |
| `domain/model/proxy` | `ProxyConfiguration` 携带按规则 ID 索引的生效结果,供发布、状态检查和校准共用 |
| `infrastructure/persistence` | 数据对象、Mapper、仓储实现、JSONB 与领域值对象转换、规则增量更新、约束变更和迁移标记 |
| `infrastructure/adapter/kong` | `KongConfigRenderer` 把每种插件的值对象转换成 Kong 的配置,并组装 Service、Route 和 Consumer |

以 `(层级,目标编号,插件名)` 建立内存索引,每条规则只解析一次,不随域名数重复计算。提交完全相同的本层记录时复用 `ConfigPublisher.change` 的变更判断跳过下发。
即使当前生效值相同,从继承改为显式覆盖仍是需要保存的变更。

[测试服务器部署](../../deploy/dev/docker-compose.yml)和[生产部署](../../deploy/prod/docker-compose.yml)都把 Kong Admin 的 `client_max_body_size` 设为 `64m`。
`KongClient` 向 `POST /config` 提交的是包含 YAML 的 JSON 对象。以最终序列化的 UTF-8 请求体为准,计入 JSON 包装和转义,上限为 64 MiB(67,108,864 字节)。检查和发送使用同一份字节数据。
超限时在发请求前返回 `422 VALIDATION_FAILED`,回滚本次变更,不写 `kong.yml`。预览和升级检查复用同一大小校验,无需向 Kong 发请求。

Kong 拒绝配置返回 `422 KONG_REJECTED`,无响应返回 `503 KONG_UNAVAILABLE`。数据库事务不能撤销 Kong 已接受的配置。
超时但实际已加载、写文件失败或提交前中断时,以已提交的数据库为准,由启动和每分钟的 `reconcile()` 修复。
通过 `/api/v1/system/status` 判断是否同步,不能把预览当作发布成功。

## 7. 迁移与旧接口兼容

### 存量数据

`schema.sql` 负责建表、建索引和可重复执行的结构变更。每次发布结构变更时在末尾追加语句,首行版本加 1,供备份和恢复脚本使用。
约束重建、数据转换和完成标记统一由 Java 启动迁移处理,沿用现有 SQL 分隔符。`gateway_migrations.version` 单独记录完成的迁移步骤。

1. 启动时先禁止配置写入和下发。当前[首次定时校准延迟 5 秒](../../gateway-bootstrap/src/main/resources/application.yml),迁移可能更久。迁移及启动校验成功前,管理接口和后台任务都不得调用 `change()` 或 `reconcile()` 发布配置。
2. Java 迁移在事务内取得与 `ConfigPublisher` 相同的变更锁,读完成标记,按顺序执行未完成的步骤。迁移本身不调用会触发下发的 `change()`。
3. 阶段 1 按[规则 ID 方案](#先稳定规则-id)重建唯一约束。阶段 2 按下表转换插件,用 `IpRestrictionConfig`、`RateLimit` 等值对象校验。直接从旧版本升级时依次执行两步,已经单独升级阶段 1 的部署只做第二步。

| 原数据 | 迁移结果 |
|---|---|
| `site_ip_rules` 中的站点名单 | 按原顺序分组为站点级 `ip-restriction` 覆盖,名单为空的一项不写 |
| `site_rules.require_key=true` | 规则级 `key-auth` 覆盖,由渲染器生成 `acl` |
| `limit_second`、`limit_minute`、`limit_hour` 至少一个有值 | 规则级 `rate-limiting` 覆盖,只保留有值的周期 |
| 无名单、无上限、未要求密钥 | 不建记录。升级时全局无默认配置,原行为不变 |

阶段 2 校验转换结果后,在同一事务中执行 `ALTER TABLE site_rules DROP CONSTRAINT IF EXISTS site_rules_require_key_check`。
该约束依赖旧列 `require_key`。切换后删除 `key-auth` 不再同步旧列,保留此约束会阻止原来要求鉴权的规则改为 `STATIC`。保留其他规则类型约束,由插件适用性校验阻止给静态规则配置鉴权。

每个步骤的变更和完成标记在同一事务提交。失败则回滚并报告对应的步骤、站点、规则及插件名,禁止发布部分结果。切换后插件只读写 `plugin_configs`,旧列和旧名单表暂留,后续版本再移除。重启时按标记跳过转换,不能仅靠 `ON CONFLICT DO NOTHING`,否则用户删除的覆盖会从旧字段重新建立。

阶段 2 起每次启动都执行第 4 节的存量记录检查,包括已完成迁移的情况。迁移提交且校验通过后才允许首次 `reconcile()`,再启用定时校准和配置写入。迁移或校验失败时停止启动,保留 Kong 当前配置和磁盘文件。

### 旧客户端与新页面

旧站点接口仍支持 `ipAllow`、`ipDeny`、`requireKey` 和 `rateLimit`,但它们只表示**对应层级的本地覆盖**,不能表达所有继承状态。

- 旧 GET 只投影站点级 IP 名单、规则级鉴权和限流的本层覆盖。继承或禁用均用原来的空名单、`false` 或省略限流表示。不能把生效值直接返回给旧表单,否则原样保存会把继承固化为覆盖。
- 未使用新插件字段的旧 POST/PUT 按原来的全量语义处理这三项。非空配置或 `true` 转为 `OVERRIDE`。空值、未传或 `false` 清除本层覆盖,已有 `DISABLED` 保持不变。其他插件和其他层级不受影响。强制期间同样保存,IP 名单仍按第 2 节合并。旧的 `ipAllow` 为空时不写 `allow`,由于全局不能设置 `allow`,站点仍无白名单限制。
- 开启上级默认策略后,旧客户端清空本地配置会恢复继承,不保证关闭插件。启用全局默认值前应先升级依赖旧字段判断访问权限的调用方,改查 `effective`。显式禁用必须使用插件接口。
- 新页面编辑站点基本信息时,站点 PUT 传 `preservePlugins: true`,保留站点和已匹配规则的插件设置。与旧插件字段混用返回 `422`。新建站点或增加规则时按[初始插件约定](#站点和规则的初始插件)一次提交,未指定的插件默认继承。删除规则仍会删除其配置,页面提交前提示。

## 8. 实施与验收

| 阶段 | 交付内容 | 通过条件 |
|---|---|---|
| 1. 稳定规则 | 规则 ID、增量更新、可延迟约束、服务名改用规则 ID | 改名、调序、带 ID 改路径不丢配置。调序后服务名不变。旧客户端按路径匹配,跨站点引用失败 |
| 2. 迁移已有插件 | 注册表、继承解析、存量迁移、旧 API 适配 | 刚从阶段 1 迁移且 Kong 已同步时,生成的 `kong.yml` 与阶段 1 逐字节相同,无需重新下发。直接从旧版升级时允许阶段 1 的服务和路由改名 |
| 3. 开放管理 | 插件接口、初始插件、预览、权限、审计、管理页面 | 新规则和初始插件一次下发。预览与同一快照的发布结果一致。覆盖、禁用、恢复、强制及解除均可验证 |
| 4. 扩展插件 | CORS、请求大小限制 | 在真实 `kong:3.9.5` 上验证预检、鉴权组合和请求大小边界,管理上传不受影响 |

插件模板和批量应用留到后续版本,0.3.0 不建 `plugin_templates` 表。后续模板按一次性复制处理,不增加继承层级,整批校验后只发布一次。

### 自动化验收

| 场景 | 预期结果 |
|---|---|
| 混合提交有 ID 和无 ID 的规则,交换两条规则的路径 | 匹配不受提交顺序影响,插件和未传的 `stripPrefix` 随静态规则 ID 保留。重复引用被拒绝,约束失败时不下发 |
| 删除读超时、取消限流或将代理改为静态 | 应清空的列实际为 SQL `NULL`。阶段 2 迁移 `require_key=true` 的规则后,先删除鉴权覆盖,再改为 `STATIC` 能成功 |
| 规则只追加 `deny`,再改为同时提交 `allow: []` | 经 JSONB 保存、读回和重启后,前者继承站点白名单,后者清空白名单。`allow: null` 返回 `422` |
| 全局强制黑名单,规则追加地址或禁用 | 追加时两部分都生效。禁用后全局黑名单仍生效。`effective` 和预览的字段来源准确,普通用户看不到全局地址 |
| 创建站点或追加受保护的规则 | 检查每次下发记录,只下发一次,首次即包含 `key-auth` 和站点专属 `acl`。初始插件无效时站点和规则均不变,下发次数为零 |
| 迁移超过 5 秒、迁移失败、重复启动 | 提交和校验前没有下发。失败时数据及完成标记一并回滚。重启不重建约束,删除覆盖后再启动不恢复旧值 |
| 预览超过 20 条规则,其中部分限制放宽 | 汇总覆盖全部受影响规则,明细最多 20 条,`truncated=true`,放宽数量不受截断影响 |
| 名单或发布请求达到边界 | 单层单名单 200 项通过、201 项拒绝。序列化后恰好 64 MiB 通过大小检查,多 1 字节即拒绝,不联系 Kong、不写文件 |

`PluginResolver` 覆盖继承组合,`SchemaTest` 覆盖升级与重入,`KongConfigRendererTest` 对比迁移前后 YAML 和重复渲染结果。
保留 `ProtectionTest` 的站点隔离、`AccessTest` 的权限、`GatewayApiTest` 的拒绝、超时及校准,以及 `ArchitectureTest` 的分层约束。

### 真实环境验收与回退

发布前在测试服务器用真实 Kong 验证同站点多个域名共用一条规则的限额,不同规则独立计数,跨站点密钥被拒绝。
确认静态补斜杠仍受 IP 限制,强制策略不影响证书验证和管理页面。用 1000 个域名、50 条规则记录 YAML 大小、最终 JSON 请求体字节数、渲染耗时和下发耗时,确认插件数量不按域名倍增。

升级前按[运维文档](../operations.md)备份数据库、静态文件和 `.env`,暂停配置写入。先在备份副本上比较迁移前后的路由、插件、鉴权和限流结果。
上线后确认 Kong 与数据库同步再开放写入。需要回退时恢复升级前的备份和对应版本的 manager,重新生成并校准 `kong.yml`。恢复备份会丢失备份之后的变更。
**禁止只降级 manager 镜像。** 旧版只读取已经停止更新的旧列和旧名单表,启动后首次校准及之后每分钟的 `reconcile()` 都可能用过期配置覆盖线上访问控制。[运维文档](../operations.md#更新)要写明这一点。

阶段 1 单独发布时(例如在 0.2.x),同样要在[运维文档](../operations.md#更新)说明业务服务和对应路由改名一次,限流计数清零一次。`schema.sql` 首行版本加 1,备份和恢复脚本用它判断备份能否恢复。
