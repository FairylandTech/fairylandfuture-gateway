package com.fairylandfuture.gateway.application.testkit;

import com.fairylandfuture.gateway.common.enums.PluginMode;
import com.fairylandfuture.gateway.common.enums.PluginScope;
import com.fairylandfuture.gateway.common.enums.SiteRuleType;
import com.fairylandfuture.gateway.common.enums.UserRole;
import com.fairylandfuture.gateway.domain.model.upstream.valueobject.Target;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * {@link MemoryDatabase} 里各张表的一行,字段与 schema.sql 的列对应,默认值也相同。
 * 测试可以直接读写字段,相当于对真实数据库执行 SQL;这样写入的值不检查约束。
 * 集合字段只能整个替换,不能修改里面的内容:回滚时按字段恢复。
 */
public final class Rows {

    private Rows() {
    }

    /**
     * 每张表都有的字段。id、createdAt 和 updatedAt 在 {@link Table#insert} 时赋值。
     */
    public abstract static class Row implements Cloneable {

        public long id;
        public boolean enabled = true;
        public Instant createdAt;
        public Instant updatedAt;

        @SuppressWarnings("unchecked")
        <R extends Row> R copy() {
            try {
                return (R) clone();
            } catch (CloneNotSupportedException e) {
                throw new AssertionError(e);
            }
        }

        /**
         * 把字段恢复成 saved 的值。回滚时不换对象:测试手里的引用仍然是这一行。
         */
        void restore(Row saved) {
            try {
                for (Field field : getClass().getFields()) {
                    if (!Modifier.isStatic(field.getModifiers())) {
                        field.set(this, field.get(saved));
                    }
                }
            } catch (IllegalAccessException e) {
                throw new AssertionError(e);
            }
        }
    }

    public static final class UserRow extends Row {

        public String name;
        public UserRole role;
    }

    public static final class ApiKeyRow extends Row {

        public long userId;
        public String name;
        public String prefix;
        public byte[] hash;
        public Instant expiresAt;
        public Instant lastUsedAt;
    }

    /**
     * upstreams 和 upstream_targets 两张表:地址总是随后端一起读写,不单独成表。
     */
    public static final class UpstreamRow extends Row {

        public String name;
        public List<Target> targets = List.of();
    }

    public static final class SiteRow extends Row {

        public String name;
        public long ownerId;
        public boolean forceHttps;
        public Integer currentRelease;
        public String externalRef;
    }

    public static final class SiteDomainRow extends Row {

        public String domain;
        public long siteId;
        public int position;
    }

    public static final class SiteRuleRow extends Row {

        public long siteId;
        public int position;
        public String path;
        public SiteRuleType type;
        public Long upstreamId;
        public boolean websocket;
        public boolean spaFallback;
        public Integer readTimeout;
        public boolean stripPrefix;
    }

    public static final class ReleaseRow extends Row {

        public long siteId;
        public int number;
        public long size;
        public int fileCount;
        public String sha256;
    }

    /**
     * privateKey 和 previousPrivateKey 是明文:加密由 gateway-infrastructure 的仓储实现负责。
     */
    public static final class CertificateRow extends Row {

        public String domain;
        /**
         * 站点的域名,与 domain 相同;管理域名的证书为 null。
         */
        public String siteDomain;
        public String directory;
        public String chain;
        public String privateKey;
        public Instant expiresAt;
        public int failures;
        public String lastError;
        public Instant lastAttemptAt;
        /**
         * 与表的默认值相同:新记录立即可以申请。
         */
        public Instant nextAttemptAt = Instant.now();
        public Instant renewalCheckedAt;
        public boolean waitingDns;
        public boolean unconfirmed;
        public String previousDirectory;
        public String previousChain;
        public String previousPrivateKey;
        public Instant previousExpiresAt;
    }

    public static final class RetainedCertificateRow extends Row {

        public String domain;
        public long ownerId;
        public String directory;
        public String chain;
        public String privateKey;
        public Instant expiresAt;
        public Instant nextAttemptAt;
        public Instant renewalCheckedAt;
        public Instant removedAt = Instant.now();
    }

    public static final class AcmeAccountRow extends Row {

        public String directory;
        public String accountUrl;
        public String privateKey;
    }

    public static final class AcmeChallengeRow extends Row {

        public String token;
        public String keyAuthorization;
    }

    public static final class AuditLogRow extends Row {

        public String userName;
        public String method;
        public String path;
        public int status;
        public String detail;
        public String ip;
    }

    /**
     * secret 是明文:加密由 gateway-infrastructure 的仓储实现负责。
     */
    public static final class SiteKeyRow extends Row {

        public long siteId;
        public String name;
        public String prefix;
        public String secret;
    }

    public static final class PluginConfigRow extends Row {

        public String pluginName;
        public PluginScope scope;
        public Long siteId;
        public Long ruleId;
        public PluginMode mode;
        /**
         * 相当于 jsonb 列:PluginConfig.toMap() 的内容,DISABLED 时为 null。读取时重新校验。
         */
        public Map<String, Object> config;
        public boolean enforced;
    }
}
