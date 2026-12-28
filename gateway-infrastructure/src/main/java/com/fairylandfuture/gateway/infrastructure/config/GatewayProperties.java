package com.fairylandfuture.gateway.infrastructure.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * application.yml 里 gateway 开头的设置。应用层和领域层需要的值由 DomainConfiguration 和外部系统接口的实现提供。
 */
@Getter
@Setter
@Validated
@ConfigurationProperties("gateway")
public class GatewayProperties {

    @NotNull
    @Size(min = 32, message = "GATEWAY_ADMIN_KEY 至少需要 32 个字符")
    private String adminKey;
    private String adminDomain;
    private List<String> adminAllow;
    /**
     * 单独部署的管理前端的地址。为空时管理域名不提供页面。
     */
    private String webUrl;
    /**
     * 本网关的公网 IP。为空时,申请证书前不检查域名解析。
     */
    private List<String> publicIps;
    /**
     * 单个站点最多绑定的域名数。
     */
    @Min(1)
    @Max(10_000)
    private int maxDomains;
    @NotNull
    @Pattern(regexp = "[0-9a-f]{64}", message = "GATEWAY_MASTER_KEY 应为 64 个十六进制字符")
    private String masterKey;
    @NotNull
    private URI kongAdminUrl;
    @NotNull
    private Path kongConfigFile;
    @NotNull
    private Path sitesDir;
    @NotNull
    @Valid
    private Release release;
    @NotNull
    private Set<String> reservedHosts;
    @NotBlank
    private String controlSubnet;
    @NotNull
    private Duration reconcileInitialDelay;
    @NotNull
    private Duration reconcileInterval;
    @NotNull
    @Valid
    private Acme acme;

    /**
     * 发布静态文件的限制,以及每个站点保留的版本数 keep。
     */
    @Getter
    @Setter
    public static class Release {

        @NotNull
        private DataSize maxUpload;
        @NotNull
        private DataSize maxExtracted;
        @Min(1)
        private int maxFiles;
        @Min(1)
        private int keep;
    }

    /**
     * 证书机构。directory 是它的 ACME 地址,email 可以为空。
     */
    @Getter
    @Setter
    public static class Acme {

        /**
         * 是否同意证书机构的服务条款。不同意时不申请证书。
         */
        private boolean termsAgreed;
        @NotNull
        private URI directory;
        private String email;
        @NotNull
        private Duration checkInterval;
        /**
         * 域名移除后,它的证书保留多久。0 表示不保留。
         */
        @NotNull
        private Duration retainRemoved;
    }
}
