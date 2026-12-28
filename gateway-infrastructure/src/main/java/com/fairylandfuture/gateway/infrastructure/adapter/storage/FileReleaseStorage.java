package com.fairylandfuture.gateway.infrastructure.adapter.storage;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.support.Hashes;
import com.fairylandfuture.gateway.domain.port.ReleaseStorage;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import jakarta.annotation.PostConstruct;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 站点目录的读写:
 * <pre>
 * sites/12/releases/7/        一个版本的文件
 * sites/12/current            指向 releases/7 的链接,static 容器从这里读取
 * sites/.tmp/                 上传和解压中的文件
 * </pre>
 */
@Slf4j
@Component
@RequiredArgsConstructor
class FileReleaseStorage implements ReleaseStorage {

    private final GatewayProperties properties;
    private final ReleaseArchive archive;

    /**
     * static 容器用另一个用户运行,需要所有用户可读。
     */
    private static void makeReadable(Path content) throws IOException {
        try (Stream<Path> paths = Files.walk(content)) {
            for (Path path : (Iterable<Path>) paths::iterator) {
                boolean directory = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(directory ? "rwxr-xr-x" : "rw-r--r--"));
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            FileSystemUtils.deleteRecursively(path);
        } catch (IOException e) {
            log.warn("删除 {} 失败,只占用磁盘空间,不影响访问", path, e);
        }
    }

    @PostConstruct
    void prepare() {
        try {
            FileSystemUtils.deleteRecursively(temp()); // 上次异常退出时留下的文件
            Files.createDirectories(temp());
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入站点目录 " + root(), e);
        }
    }

    @Override
    public StagedRelease stage(InputStream upload) throws IOException {
        Path workDir = Files.createTempDirectory(temp(), "upload");
        try {
            Path zip = workDir.resolve("upload.zip");
            String sha256 = save(upload, zip);
            Path content = Files.createDirectory(workDir.resolve("content"));
            ReleaseArchive.Content extracted = archive.extract(zip, content);
            Files.delete(zip);
            makeReadable(content);
            log.info("上传的 zip 已解压,共 {} 个文件、{} 字节,SHA-256 {}",
                    extracted.getFileCount(), extracted.getSize(), sha256);
            return new Staged(workDir, content, extracted.getSize(), extracted.getFileCount(), sha256);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(workDir);
            throw e;
        }
    }

    @Override
    public void install(StagedRelease staged, long siteId, int number) {
        Path release = release(siteId, number);
        try {
            // 数据库里没有这个版本,已有的目录只可能是上次没有完成的发布
            FileSystemUtils.deleteRecursively(release);
            Files.createDirectories(release.getParent());
            Files.move(((Staged) staged).getContent(), release, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("写入 " + release + " 失败", e);
        }
    }

    @Override
    public boolean exists(long siteId, int number) {
        return Files.isDirectory(release(siteId, number));
    }

    /**
     * 替换链接是原子操作。
     */
    @Override
    public void activate(long siteId, int number) {
        Path current = site(siteId).resolve("current");
        Path target = Path.of("releases", String.valueOf(number));
        try {
            if (!exists(siteId, number)) {
                throw new IOException("版本目录不存在:" + release(siteId, number));
            }
            if (Files.isSymbolicLink(current) && Files.readSymbolicLink(current).equals(target)) {
                return;
            }
            Path next = site(siteId).resolve("current.next");
            Files.deleteIfExists(next);
            Files.createSymbolicLink(next, target);
            Files.move(next, current, StandardCopyOption.ATOMIC_MOVE);
            log.info("站点 {} 的链接已指向版本 {}", siteId, number);
        } catch (IOException e) {
            throw new UncheckedIOException("切换站点 " + siteId + " 的版本失败", e);
        }
    }

    @Override
    public void deactivate(long siteId) {
        try {
            if (Files.deleteIfExists(site(siteId).resolve("current"))) {
                log.info("站点 {} 没有已发布的版本,已删除多余的链接", siteId);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void deleteRelease(long siteId, int number) {
        deleteQuietly(release(siteId, number));
    }

    @Override
    public void deleteSite(long siteId) {
        deleteQuietly(site(siteId));
    }

    private Path root() {
        return properties.getSitesDir().toAbsolutePath().normalize();
    }

    private Path temp() {
        return root().resolve(".tmp");
    }

    private Path site(long siteId) {
        return root().resolve(String.valueOf(siteId));
    }

    private Path release(long siteId, int number) {
        return site(siteId).resolve("releases").resolve(String.valueOf(number));
    }

    private String save(InputStream upload, Path zip) throws IOException {
        DataSize maxUpload = properties.getRelease().getMaxUpload();
        MessageDigest digest = Hashes.newSha256();
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = new DigestInputStream(upload, digest); OutputStream out = Files.newOutputStream(zip)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                size += read;
                if (size > maxUpload.toBytes()) {
                    throw DomainException.tooLarge(ErrorCode.PACKAGE_TOO_LARGE,
                            "zip 超过 " + maxUpload.toMegabytes() + " MB", Map.of("maxUploadBytes", maxUpload.toBytes()));
                }
                out.write(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /**
     * 已解压、等待发布的文件。用完必须关闭,没有发布的会被删除。
     */
    @Getter
    @AllArgsConstructor
    private static final class Staged implements StagedRelease {

        private final Path workDir;
        private final Path content;
        private final long size;
        private final int fileCount;
        private final String sha256;

        @Override
        public void close() {
            deleteQuietly(workDir);
        }
    }
}
