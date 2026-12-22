package com.fairylandfuture.gateway.infrastructure.adapter.storage;

import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import org.springframework.util.unit.DataSize;

import java.nio.file.Path;

/**
 * 不启动 Spring 时给存储用的设置。
 */
final class StorageSettings {

    static final long MAX_UPLOAD = DataSize.ofMegabytes(1).toBytes();
    static final long MAX_EXTRACTED = DataSize.ofMegabytes(2).toBytes();
    static final int MAX_FILES = 10;

    private StorageSettings() {
    }

    /**
     * 上限比 application.yml 的默认值小得多,测试才不用生成几百 MB 的文件。
     */
    static GatewayProperties in(Path sitesDir) {
        GatewayProperties.Release release = new GatewayProperties.Release();
        release.setMaxUpload(DataSize.ofBytes(MAX_UPLOAD));
        release.setMaxExtracted(DataSize.ofBytes(MAX_EXTRACTED));
        release.setMaxFiles(MAX_FILES);
        GatewayProperties properties = new GatewayProperties();
        properties.setSitesDir(sitesDir);
        properties.setRelease(release);
        return properties;
    }
}
