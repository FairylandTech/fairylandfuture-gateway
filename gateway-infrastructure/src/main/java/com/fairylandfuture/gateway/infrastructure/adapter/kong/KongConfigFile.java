package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * Kong 启动时读取的 kong.yml。manager 停机时,Kong 靠它恢复。
 */
@Component
@RequiredArgsConstructor
class KongConfigFile {

    private final GatewayProperties properties;

    boolean contains(String yaml) {
        Path file = file();
        try {
            return Files.exists(file) && Files.readString(file).equals(yaml);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * 先写临时文件再改名,断电时也不会留下只写了一半的配置。写不了时抛出 {@link ProxyFileException}。
     */
    void write(String yaml) {
        Path file = file();
        try {
            Path temp = Files.createTempFile(file.getParent(), "kong", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try {
                Files.write(temp, yaml.getBytes(StandardCharsets.UTF_8));
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new ProxyFileException("写入 " + file + " 失败", e);
        }
    }

    private Path file() {
        return properties.getKongConfigFile().toAbsolutePath();
    }
}
