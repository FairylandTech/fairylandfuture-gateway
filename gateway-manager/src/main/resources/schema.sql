-- 表结构版本:7
-- manager 每次启动都会完整执行一遍本文件,所以每条语句都必须可以重复执行(if not exists 等)。
-- 修改表结构时不要改已有的建表语句,它们对已有的数据库不起作用。在文件末尾添加新的语句,并把第一行的版本加 1。
-- 备份和恢复的脚本用第一行的版本判断备份能否恢复。

-- 每个表都有 id、enabled、created_at、updated_at。
-- enabled 表示启用或停用,不表示删除:停用的数据保留,可以随时恢复。目前只有 users 的 enabled 生效,其他表预留。

create table if not exists users
(
    id         bigint generated always as identity primary key,
    name       text        not null unique,
    role       text        not null check (role in ('ADMIN', 'USER')),
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
comment on table users is '用户';
comment on column users.id is '主键 ID';
comment on column users.name is '用户名,不能重复';
comment on column users.role is '角色:ADMIN 管理员,USER 普通用户';
comment on column users.enabled is '是否启用:true 启用,false 停用。停用后该用户的全部密钥立即失效,他的站点继续运行';
comment on column users.created_at is '创建时间';
comment on column users.updated_at is '更新时间';

-- 内置管理员,id 固定为 1,使用 .env 里的 GATEWAY_ADMIN_KEY
insert into users (name, role)
select 'admin', 'ADMIN'
where not exists (select 1 from users);

create table if not exists api_keys
(
    id           bigint generated always as identity primary key,
    user_id      bigint      not null references users (id) on delete cascade,
    name         text        not null,
    prefix       text        not null,
    hash         bytea       not null unique,
    expires_at   timestamptz,
    last_used_at timestamptz,
    enabled      boolean     not null default true,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now()
);
create index if not exists api_keys_user_id_idx on api_keys (user_id);
comment on table api_keys is '用户的 API 密钥';
comment on column api_keys.id is '主键 ID';
comment on column api_keys.user_id is '所属用户 ID,删除用户时一起删除';
comment on column api_keys.name is '密钥名称,用于区分用途';
comment on column api_keys.prefix is '密钥的开头部分,用于辨认';
comment on column api_keys.hash is '密钥的哈希值,用于验证。完整的密钥不保存';
comment on column api_keys.expires_at is '过期时间,为空时永不过期';
comment on column api_keys.last_used_at is '最近一次使用的时间,每分钟最多更新一次,没有使用过时为空';
comment on column api_keys.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column api_keys.created_at is '创建时间';
comment on column api_keys.updated_at is '更新时间,只更新 last_used_at 时不变';

create table if not exists upstreams
(
    id         bigint generated always as identity primary key,
    name       text        not null unique,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
comment on table upstreams is '后端,站点的 PROXY 规则把请求转发到这里';
comment on column upstreams.id is '主键 ID';
comment on column upstreams.name is '后端名称,不能重复';
comment on column upstreams.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column upstreams.created_at is '创建时间';
comment on column upstreams.updated_at is '更新时间';

create table if not exists upstream_targets
(
    id          bigint generated always as identity primary key,
    upstream_id bigint      not null references upstreams (id) on delete cascade,
    position    int         not null,
    host        text        not null,
    port        int         not null check (port between 1 and 65535),
    enabled     boolean     not null default true,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    unique (upstream_id, position)
);
comment on table upstream_targets is '后端的地址,一个后端可以有多个。修改后端时全部删除并重新添加';
comment on column upstream_targets.id is '主键 ID';
comment on column upstream_targets.upstream_id is '所属后端 ID,删除后端时一起删除';
comment on column upstream_targets.position is '在后端中的顺序,从 0 开始';
comment on column upstream_targets.host is '主机名或 IP';
comment on column upstream_targets.port is '端口,1 到 65535';
comment on column upstream_targets.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column upstream_targets.created_at is '创建时间';
comment on column upstream_targets.updated_at is '更新时间';

create table if not exists sites
(
    id              bigint generated always as identity primary key,
    name            text        not null,
    owner_id        bigint      not null references users (id),
    force_https     boolean     not null,
    current_release int,
    enabled         boolean     not null default true,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);
create index if not exists sites_owner_id_idx on sites (owner_id);
comment on table sites is '站点';
comment on column sites.id is '主键 ID';
comment on column sites.name is '站点名称';
comment on column sites.owner_id is '所有者的用户 ID,名下有站点的用户不能删除';
comment on column sites.force_https is '有证书时是否把 HTTP 跳转到 HTTPS';
comment on column sites.current_release is '正在使用的发布版本号,没有发布过时为空';
comment on column sites.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column sites.created_at is '创建时间';
comment on column sites.updated_at is '更新时间,只切换发布版本时不变';

create table if not exists site_domains
(
    id         bigint generated always as identity primary key,
    domain     text        not null unique,
    site_id    bigint      not null references sites (id) on delete cascade,
    position   int         not null,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index if not exists site_domains_site_id_idx on site_domains (site_id);
comment on table site_domains is '站点的域名';
comment on column site_domains.id is '主键 ID';
comment on column site_domains.domain is '域名,统一存小写的 punycode。不能重复,保证一个域名只属于一个站点';
comment on column site_domains.site_id is '所属站点 ID,删除站点时一起删除';
comment on column site_domains.position is '在站点中的顺序,从 0 开始';
comment on column site_domains.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column site_domains.created_at is '创建时间';
comment on column site_domains.updated_at is '更新时间';

create table if not exists site_rules
(
    id           bigint generated always as identity primary key,
    site_id      bigint      not null references sites (id) on delete cascade,
    position     int         not null,
    path         text        not null,
    type         text        not null,
    upstream_id  bigint references upstreams (id),
    websocket    boolean     not null,
    spa_fallback boolean     not null,
    enabled      boolean     not null default true,
    created_at   timestamptz not null default now(),
    updated_at   timestamptz not null default now(),
    unique (site_id, position),
    unique (site_id, path),
    constraint site_rules_type_check check (
        case type
            when 'PROXY' then upstream_id is not null and not spa_fallback
            when 'STATIC' then upstream_id is null and not websocket
            else false
            end)
);
create index if not exists site_rules_upstream_id_idx on site_rules (upstream_id);
comment on table site_rules is '站点的路径规则。修改站点时按编号或路径对应原有的规则,对应上的原地修改,编号不变;没有对应上的删除';
comment on column site_rules.id is '主键 ID';
comment on column site_rules.site_id is '所属站点 ID,删除站点时一起删除';
comment on column site_rules.position is '在站点中的顺序,从 0 开始。同一站点内不能重复,提交时才检查,所以可以交换两条规则的顺序';
comment on column site_rules.path is '匹配的路径,同一站点内不能重复,提交时才检查,所以可以交换两条规则的路径';
comment on column site_rules.type is '规则类型:PROXY 转发到后端,STATIC 静态文件';
comment on column site_rules.upstream_id is '转发到的后端 ID,只用于 PROXY,STATIC 时为空';
comment on column site_rules.websocket is '是否支持 WebSocket,只用于 PROXY,STATIC 时为 false';
comment on column site_rules.spa_fallback is '找不到文件时是否返回首页(单页应用),只用于 STATIC,PROXY 时为 false';
comment on column site_rules.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column site_rules.created_at is '创建时间';
comment on column site_rules.updated_at is '更新时间';

create table if not exists releases
(
    id         bigint generated always as identity primary key,
    site_id    bigint      not null references sites (id) on delete cascade,
    number     int         not null,
    size       bigint      not null,
    file_count int         not null,
    sha256     text        not null,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (site_id, number)
);
comment on table releases is '站点静态文件的发布版本';
comment on column releases.id is '主键 ID';
comment on column releases.site_id is '所属站点 ID,删除站点时一起删除';
comment on column releases.number is '版本号,同一站点内不能重复';
comment on column releases.size is '文件总大小,单位字节';
comment on column releases.file_count is '文件数量';
comment on column releases.sha256 is '上传的压缩包的 SHA-256 校验值';
comment on column releases.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用。正在使用的版本见 sites.current_release';
comment on column releases.created_at is '创建时间';
comment on column releases.updated_at is '更新时间';

create table if not exists certificates
(
    id                 bigint generated always as identity primary key,
    domain             text        not null unique,
    site_domain        text references site_domains (domain) on delete cascade,
    directory          text,
    chain              text,
    private_key        bytea,
    expires_at         timestamptz,
    failures           int         not null default 0,
    last_error         text,
    last_attempt_at    timestamptz,
    next_attempt_at    timestamptz not null default now(),
    renewal_checked_at timestamptz,
    enabled            boolean     not null default true,
    created_at         timestamptz not null default now(),
    updated_at         timestamptz not null default now(),
    check (num_nulls(directory, chain, private_key, expires_at) in (0, 4)),
    check (site_domain = domain)
);
create index if not exists certificates_site_domain_idx on certificates (site_domain);
comment on table certificates is '域名的证书,每个域名一张。directory、chain、private_key、expires_at 在第一次签发成功后才有值,续期失败时保留旧证书';
comment on column certificates.id is '主键 ID';
comment on column certificates.domain is '证书的域名,不能重复';
comment on column certificates.site_domain is '站点的域名,与 domain 相同,管理域名为空。删除站点的域名时,一起删除它的证书';
comment on column certificates.directory is '签发证书的 ACME 地址';
comment on column certificates.chain is '证书链,PEM 格式';
comment on column certificates.private_key is '证书私钥,用 GATEWAY_MASTER_KEY 加密';
comment on column certificates.expires_at is '证书的过期时间';
comment on column certificates.failures is '连续失败的次数,签发成功后清零';
comment on column certificates.last_error is '最近一次失败的原因,签发成功后清空';
comment on column certificates.last_attempt_at is '最近一次申请的时间,没有申请过时为空';
comment on column certificates.next_attempt_at is '下次申请的时间。有证书且没有失败时,是计划续期的时间';
comment on column certificates.renewal_checked_at is '最近一次向证书机构查询建议续期时间的时间,签发成功时也会更新';
comment on column certificates.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column certificates.created_at is '创建时间';
comment on column certificates.updated_at is '更新时间';

create table if not exists acme_accounts
(
    id          bigint generated always as identity primary key,
    directory   text        not null unique,
    account_url text        not null,
    private_key bytea       not null,
    enabled     boolean     not null default true,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);
comment on table acme_accounts is '证书机构的账号,每个 ACME 地址(测试、正式)各有一个';
comment on column acme_accounts.id is '主键 ID';
comment on column acme_accounts.directory is 'ACME 地址,不能重复';
comment on column acme_accounts.account_url is '证书机构返回的账号地址';
comment on column acme_accounts.private_key is '账号私钥,用 GATEWAY_MASTER_KEY 加密';
comment on column acme_accounts.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column acme_accounts.created_at is '创建时间';
comment on column acme_accounts.updated_at is '更新时间';

create table if not exists acme_challenges
(
    id                bigint generated always as identity primary key,
    token             text        not null unique,
    key_authorization text        not null,
    enabled           boolean     not null default true,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now()
);
comment on table acme_challenges is '签发证书时的域名验证应答,验证结束后删除,最多保留 1 天';
comment on column acme_challenges.id is '主键 ID';
comment on column acme_challenges.token is '证书机构给出的验证标识,不能重复';
comment on column acme_challenges.key_authorization is '证书机构访问验证地址时返回的内容';
comment on column acme_challenges.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column acme_challenges.created_at is '创建时间';
comment on column acme_challenges.updated_at is '更新时间';

create table if not exists audit_logs
(
    id         bigint generated always as identity primary key,
    user_name  text        not null,
    method     text        not null,
    path       text        not null,
    status     int         not null,
    detail     text,
    ip         text        not null,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
comment on table audit_logs is '操作日志,只添加,不修改';
comment on column audit_logs.id is '主键 ID';
comment on column audit_logs.user_name is '操作人的用户名';
comment on column audit_logs.method is 'HTTP 方法';
comment on column audit_logs.path is '请求路径';
comment on column audit_logs.status is 'HTTP 状态码';
comment on column audit_logs.detail is '操作说明,没有时为空';
comment on column audit_logs.ip is '来源 IP';
comment on column audit_logs.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column audit_logs.created_at is '创建时间,即操作时间';
comment on column audit_logs.updated_at is '更新时间';

-- 站点的限流、IP 黑白名单和接口鉴权。

alter table site_rules
    add column if not exists require_key  boolean not null default false
        constraint site_rules_require_key_check check (type = 'PROXY' or not require_key),
    add column if not exists limit_second int check (limit_second > 0),
    add column if not exists limit_minute int check (limit_minute > 0),
    add column if not exists limit_hour   int check (limit_hour > 0);
comment on column site_rules.require_key is '0.2.x:访问时是否必须带上站点的访问密钥。0.3.0 起改存在 plugin_configs,不再修改';
comment on column site_rules.limit_second is '0.2.x:每秒最多的请求数。0.3.0 起改存在 plugin_configs,不再修改';
comment on column site_rules.limit_minute is '0.2.x:每分钟最多的请求数。0.3.0 起改存在 plugin_configs,不再修改';
comment on column site_rules.limit_hour is '0.2.x:每小时最多的请求数。0.3.0 起改存在 plugin_configs,不再修改';

create table if not exists site_ip_rules
(
    id         bigint generated always as identity primary key,
    site_id    bigint      not null references sites (id) on delete cascade,
    position   int         not null,
    action     text        not null check (action in ('ALLOW', 'DENY')),
    cidr       text        not null,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (site_id, position)
);
comment on table site_ip_rules is '0.2.x 的站点 IP 黑白名单。0.3.0 起改存在 plugin_configs,这张表不再修改,以后的版本删除';
comment on column site_ip_rules.id is '主键 ID';
comment on column site_ip_rules.site_id is '所属站点 ID,删除站点时一起删除';
comment on column site_ip_rules.position is '在站点中的顺序,从 0 开始';
comment on column site_ip_rules.action is '作用:ALLOW 白名单,DENY 黑名单';
comment on column site_ip_rules.cidr is 'IP 或网段,IPv4 或 IPv6';
comment on column site_ip_rules.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column site_ip_rules.created_at is '创建时间';
comment on column site_ip_rules.updated_at is '更新时间';

create table if not exists site_keys
(
    id         bigint generated always as identity primary key,
    site_id    bigint      not null references sites (id) on delete cascade,
    name       text        not null,
    prefix     text        not null,
    secret     bytea       not null,
    enabled    boolean     not null default true,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index if not exists site_keys_site_id_idx on site_keys (site_id);
comment on table site_keys is '站点的访问密钥,访客用它访问需要鉴权的规则。与管理 API 的 api_keys 无关';
comment on column site_keys.id is '主键 ID';
comment on column site_keys.site_id is '所属站点 ID,删除站点时一起删除';
comment on column site_keys.name is '密钥名称,用于区分调用方';
comment on column site_keys.prefix is '密钥的开头部分,用于辨认';
comment on column site_keys.secret is '完整的密钥,用 GATEWAY_MASTER_KEY 加密。Kong 需要原文,所以不能只保存哈希';
comment on column site_keys.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column site_keys.created_at is '创建时间';
comment on column site_keys.updated_at is '更新时间';

-- 转发规则的读超时。

alter table site_rules
    add column if not exists read_timeout int
        constraint site_rules_read_timeout_check check (
            read_timeout is null or (type = 'PROXY' and read_timeout between 1 and 3600));
comment on column site_rules.read_timeout is '等待后端返回数据的最长秒数,只用于 PROXY。为空时使用默认值:60 秒,支持 WebSocket 时 3600 秒';

-- 静态规则去掉路径前缀、站点的外部标识、签发证书前检查域名解析,以及移除域名后保留证书。

-- 默认值是 false:已有的规则按原来的方式查找文件,新建的规则由程序写入 true
alter table site_rules
    add column if not exists strip_prefix boolean not null default false
        constraint site_rules_strip_prefix_check check (type = 'STATIC' or not strip_prefix);
comment on column site_rules.strip_prefix is '查找文件前是否先去掉 path,只用于 STATIC,PROXY 时为 false。0.2.1 及以前的规则为 false';

alter table sites
    add column if not exists external_ref text;
create unique index if not exists sites_owner_id_external_ref_idx on sites (owner_id, external_ref);
comment on column sites.external_ref is '调用方自己的标识,同一所有者内不能重复,没有设置时为空';

alter table certificates
    add column if not exists waiting_dns boolean not null default false;
comment on column certificates.waiting_dns is '域名是否还没有解析到本网关。为 true 时没有向证书机构申请,last_error 是解析情况';

create table if not exists retained_certificates
(
    id                 bigint generated always as identity primary key,
    domain             text        not null,
    owner_id           bigint      not null references users (id) on delete cascade,
    directory          text        not null,
    chain              text        not null,
    private_key        bytea       not null,
    expires_at         timestamptz not null,
    next_attempt_at    timestamptz not null,
    renewal_checked_at timestamptz,
    removed_at         timestamptz not null default now(),
    enabled            boolean     not null default true,
    created_at         timestamptz not null default now(),
    updated_at         timestamptz not null default now(),
    unique (owner_id, domain)
);
comment on table retained_certificates is '已移除的域名的证书,保留一段时间。同一用户重新绑定时直接使用,不用重新签发';
comment on column retained_certificates.id is '主键 ID';
comment on column retained_certificates.domain is '证书的域名';
comment on column retained_certificates.owner_id is '移除时站点的所有者,只有他能再次使用。删除用户时一起删除';
comment on column retained_certificates.directory is '签发证书的 ACME 地址';
comment on column retained_certificates.chain is '证书链,PEM 格式';
comment on column retained_certificates.private_key is '证书私钥,用 GATEWAY_MASTER_KEY 加密';
comment on column retained_certificates.expires_at is '证书的过期时间';
comment on column retained_certificates.next_attempt_at is '计划续期的时间,重新绑定后继续使用';
comment on column retained_certificates.renewal_checked_at is '最近一次向证书机构查询建议续期时间的时间';
comment on column retained_certificates.removed_at is '域名被移除的时间,从这时开始计算保留时间';
comment on column retained_certificates.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column retained_certificates.created_at is '创建时间';
comment on column retained_certificates.updated_at is '更新时间';

-- 规则改用稳定的编号。site_rules 的两个唯一约束改为提交时检查,由 manager 启动时的迁移完成,不写在这里:
-- 本文件每次启动都执行,删除再添加约束会每次都锁表、重建索引。

create table if not exists gateway_migrations
(
    id          bigint generated always as identity primary key,
    version     int         not null unique,
    description text        not null,
    enabled     boolean     not null default true,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);
comment on table gateway_migrations is 'manager 启动时执行的迁移,每个已完成的步骤一条记录。步骤的修改和这条记录在同一个事务里提交,已有记录的步骤不再执行';
comment on column gateway_migrations.id is '主键 ID';
comment on column gateway_migrations.version is '迁移步骤的编号,不能重复,按从小到大的顺序执行';
comment on column gateway_migrations.description is '迁移步骤的说明';
comment on column gateway_migrations.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用';
comment on column gateway_migrations.created_at is '创建时间,即这个步骤完成的时间';
comment on column gateway_migrations.updated_at is '更新时间';

-- 插件配置的继承:全局、站点和规则三层,每层只保存显式的设置。
-- 已有的 IP 黑白名单、访问密钥和限流由 manager 启动时的迁移转换过来。

-- plugin_configs 用 (site_id, rule_id) 引用规则,保证规则属于这个站点。外键要求被引用的列有不可延迟的唯一索引
create unique index if not exists site_rules_site_id_id_idx on site_rules (site_id, id);

create table if not exists plugin_configs
(
    id          bigint generated always as identity primary key,
    plugin_name text        not null,
    scope_type  text        not null,
    site_id     bigint references sites (id) on delete cascade,
    rule_id     bigint,
    mode        text        not null,
    config      jsonb,
    enforced    boolean     not null default false,
    enabled     boolean     not null default true,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint plugin_configs_rule_fkey foreign key (site_id, rule_id)
        references site_rules (site_id, id) on delete cascade,
    constraint plugin_configs_scope_check check (
        case scope_type
            when 'GLOBAL' then site_id is null and rule_id is null
            when 'SITE' then site_id is not null and rule_id is null and not enforced
            when 'RULE' then site_id is not null and rule_id is not null and not enforced
            else false
            end),
    constraint plugin_configs_mode_check check (
        case mode
            when 'OVERRIDE' then config is not null and jsonb_typeof(config) = 'object'
            when 'DISABLED' then config is null and scope_type <> 'GLOBAL'
            else false
            end)
);
create unique index if not exists plugin_configs_global_idx on plugin_configs (plugin_name) where scope_type = 'GLOBAL';
create unique index if not exists plugin_configs_site_idx on plugin_configs (site_id, plugin_name) where scope_type = 'SITE';
create unique index if not exists plugin_configs_rule_idx on plugin_configs (site_id, rule_id, plugin_name)
    where scope_type = 'RULE';
comment on table plugin_configs is '插件在全局、站点或规则上的显式设置,没有记录表示继承上级。不保存继承来的值和生成的 Kong 配置';
comment on column plugin_configs.id is '主键 ID';
comment on column plugin_configs.plugin_name is '插件名,如 rate-limiting。manager 启动时检查是否认识';
comment on column plugin_configs.scope_type is '层级:GLOBAL 全局,SITE 站点,RULE 规则';
comment on column plugin_configs.site_id is '站点 ID,全局时为空。删除站点时一起删除';
comment on column plugin_configs.rule_id is '规则 ID,只用于 RULE。删除规则时一起删除';
comment on column plugin_configs.mode is '本层的选择:OVERRIDE 使用 config 替换上级的配置,DISABLED 不启用并且不再向上查找。全局只能是 OVERRIDE';
comment on column plugin_configs.config is '本层填写的配置,JSON 对象。DISABLED 时为空';
comment on column plugin_configs.enforced is '是否强制下级使用这份配置,只有全局可以为 true';
comment on column plugin_configs.enabled is '是否启用:true 启用,false 停用。预留,程序暂未使用,不表示插件是否启用';
comment on column plugin_configs.created_at is '创建时间';
comment on column plugin_configs.updated_at is '更新时间';

alter table certificates
    add column if not exists previous_directory   text,
    add column if not exists previous_chain       text,
    add column if not exists previous_private_key bytea,
    add column if not exists previous_expires_at  timestamptz;
alter table certificates
    add column if not exists unconfirmed boolean not null default false
        constraint certificates_unconfirmed_check check (
            num_nulls(previous_directory, previous_chain, previous_private_key, previous_expires_at) in (0, 4)
                and (unconfirmed or previous_chain is null)
                and (not unconfirmed or chain is not null));
comment on column certificates.unconfirmed is '证书还没有被 Kong 接受过,例如签好时 Kong 没有响应。Kong 接受后改为 false;Kong 拒绝时换回 previous_* 中原来的证书';
comment on column certificates.previous_directory is '还没有被 Kong 接受的证书替换掉的证书的 ACME 地址。没有被替换的证书时为空,Kong 接受后清空';
comment on column certificates.previous_chain is '被替换的证书链,PEM 格式。Kong 拒绝新证书时恢复使用';
comment on column certificates.previous_private_key is '被替换的证书私钥,用 GATEWAY_MASTER_KEY 加密';
comment on column certificates.previous_expires_at is '被替换的证书的过期时间';
