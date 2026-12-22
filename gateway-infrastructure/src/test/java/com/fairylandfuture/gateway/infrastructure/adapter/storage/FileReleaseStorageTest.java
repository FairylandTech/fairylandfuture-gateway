package com.fairylandfuture.gateway.infrastructure.adapter.storage;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.domain.port.StagedRelease;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.LinkOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static com.fairylandfuture.gateway.infrastructure.adapter.storage.Zips.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 站点目录的结构、权限和版本切换。zip 内容的检查在 ReleaseArchiveTest。
 */
class FileReleaseStorageTest {

    @TempDir
    Path temp;
    private Path root;
    private FileReleaseStorage storage;

    @BeforeEach
    void createStorage() {
        root = temp.resolve("sites");
        GatewayProperties properties = StorageSettings.in(root);
        storage = new FileReleaseStorage(properties, new ReleaseArchive(properties));
        storage.prepare();
    }

    @Test
    void stagesUploadWithoutPublishingIt() throws Exception {
        byte[] upload = zip("index.html", "v1", "assets/app.js", "js");

        try (StagedRelease staged = stage(upload)) {
            assertThat(staged.getSize()).isEqualTo(4);
            assertThat(staged.getFileCount()).isEqualTo(2);
            assertThat(staged.getSha256())
                    .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(upload)));
            assertThat(children(root)).containsExactly(".tmp");
        }
        assertThat(children(root.resolve(".tmp"))).as("没有发布的在关闭时删除").isEmpty();
    }

    @Test
    void installsReleaseIntoItsOwnDirectory() throws IOException {
        install(3, 7, "index.html", "v7", "assets/app.js", "js");

        Path release = root.resolve("3/releases/7");
        assertThat(release.resolve("index.html")).hasContent("v7");
        assertThat(release.resolve("assets/app.js")).hasContent("js");
        assertThat(storage.exists(3, 7)).isTrue();
        assertThat(storage.exists(3, 8)).isFalse();
        assertThat(storage.exists(4, 7)).isFalse();
        assertThat(root.resolve("3/current")).as("还没有对外生效").doesNotExist();
        assertThat(children(root.resolve(".tmp"))).isEmpty();
    }

    /**
     * static 容器用另一个用户运行。测试机器的 umask 通常本来就给出可读的权限,
     * 所以解压后先收回其他用户的权限,才能看出存储是否设置了权限。
     */
    @Test
    void makesPublishedFilesReadableByEveryone() throws IOException {
        GatewayProperties properties = StorageSettings.in(root);
        storage = new FileReleaseStorage(properties, new ReleaseArchive(properties) {
            @Override
            Content extract(Path zip, Path target) throws IOException {
                Content content = super.extract(zip, target);
                try (Stream<Path> paths = Files.walk(target)) {
                    for (Path path : paths.toList()) {
                        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
                    }
                }
                return content;
            }
        });

        install(1, 1, "index.html", "v1", "assets/app.js", "js");

        Path release = root.resolve("1/releases/1");
        assertThat(permissions(release)).isEqualTo("rwxr-xr-x");
        assertThat(permissions(release.resolve("assets"))).isEqualTo("rwxr-xr-x");
        assertThat(permissions(release.resolve("assets/app.js"))).isEqualTo("rw-r--r--");
        assertThat(permissions(release.resolve("index.html"))).isEqualTo("rw-r--r--");
    }

    @Test
    void replacesLeftoverOfUnfinishedRelease() throws IOException {
        Path release = Files.createDirectories(root.resolve("1/releases/1"));
        Files.writeString(release.resolve("old.txt"), "old");

        install(1, 1, "index.html", "v1");

        assertThat(children(release)).containsExactly("index.html");
    }

    @Test
    void currentIsRelativeLinkToTheActiveRelease() throws IOException {
        install(1, 1, "index.html", "v1");
        install(1, 2, "index.html", "v2");
        Path current = root.resolve("1/current");

        storage.activate(1, 1);
        assertThat(Files.readSymbolicLink(current)).as("在 static 容器里也有效").isEqualTo(Path.of("releases/1"));
        assertThat(current.resolve("index.html")).hasContent("v1");

        storage.activate(1, 2);
        assertThat(Files.readSymbolicLink(current)).isEqualTo(Path.of("releases/2"));
        assertThat(current.resolve("index.html")).hasContent("v2");

        storage.activate(1, 1);
        assertThat(current.resolve("index.html")).hasContent("v1");
        assertThat(children(root.resolve("1"))).containsExactlyInAnyOrder("current", "releases");
    }

    /**
     * 启动时按数据库恢复链接,已经正确的链接不替换。
     */
    @Test
    void activatingTheActiveReleaseAgainKeepsTheLink() throws IOException {
        install(1, 1, "index.html", "v1");
        storage.activate(1, 1);
        Path site = root.resolve("1");
        // 目录改为只读:只要试图替换链接就会失败
        Files.setPosixFilePermissions(site, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThatCode(() -> storage.activate(1, 1)).doesNotThrowAnyException();
        } finally {
            Files.setPosixFilePermissions(site, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void activationRecoversFromInterruptedSwitch() throws IOException {
        install(1, 1, "index.html", "v1");
        Files.createSymbolicLink(root.resolve("1/current.next"), Path.of("releases/9"));

        storage.activate(1, 1);

        assertThat(root.resolve("1/current/index.html")).hasContent("v1");
        assertThat(Files.exists(root.resolve("1/current.next"), LinkOption.NOFOLLOW_LINKS)).isFalse();
    }

    @Test
    void cannotActivateMissingRelease() throws IOException {
        install(1, 1, "index.html", "v1");
        storage.activate(1, 1);

        assertThatThrownBy(() -> storage.activate(1, 2)).isInstanceOf(UncheckedIOException.class);

        assertThat(root.resolve("1/current/index.html")).hasContent("v1");
    }

    @Test
    void deactivateRemovesOnlyTheLink() throws IOException {
        install(1, 1, "index.html", "v1");
        storage.activate(1, 1);

        storage.deactivate(1);
        storage.deactivate(1);
        storage.deactivate(2);

        assertThat(Files.exists(root.resolve("1/current"), LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(root.resolve("1/releases/1/index.html")).hasContent("v1");
    }

    @Test
    void deletesOneRelease() throws IOException {
        install(1, 1, "index.html", "v1");
        install(1, 2, "index.html", "v2");
        storage.activate(1, 2);

        storage.deleteRelease(1, 1);
        storage.deleteRelease(1, 9);

        assertThat(children(root.resolve("1/releases"))).containsExactly("2");
        assertThat(root.resolve("1/current/index.html")).hasContent("v2");
    }

    @Test
    void deletesAllFilesOfOneSite() throws IOException {
        install(1, 1, "index.html", "v1");
        install(2, 1, "index.html", "other");
        storage.activate(1, 1);

        storage.deleteSite(1);
        storage.deleteSite(9);

        assertThat(children(root)).containsExactlyInAnyOrder(".tmp", "2");
        assertThat(root.resolve("2/releases/1/index.html")).hasContent("other");
    }

    @Test
    void rejectsTooLargeUploadAndLeavesNothing() {
        byte[] upload = new byte[(int) StorageSettings.MAX_UPLOAD + 1];
        new Random(1).nextBytes(upload);

        assertThatThrownBy(() -> stage(upload)).isInstanceOfSatisfying(DomainException.class, e -> {
            assertThat(e.getType()).isEqualTo(DomainException.Type.TOO_LARGE);
            assertThat(e.getCode()).isEqualTo(ErrorCode.PACKAGE_TOO_LARGE);
            assertThat(e.getDetails()).isEqualTo(Map.of("maxUploadBytes", StorageSettings.MAX_UPLOAD));
        });
        assertThat(children(root.resolve(".tmp"))).isEmpty();
    }

    @Test
    void leavesNothingWhenUploadIsInvalid() {
        for (byte[] bad : List.of(new byte[0], zip("index.html", "x", "../evil", "x"), zip("readme.txt", "x"))) {
            assertThatThrownBy(() -> stage(bad)).isInstanceOf(DomainException.class);
            assertThat(children(root.resolve(".tmp"))).isEmpty();
        }
    }

    @Test
    void startupCreatesTheDirectoryAndRemovesLeftoverUploads() throws IOException {
        assertThat(root.resolve(".tmp")).isDirectory();
        Files.createDirectories(root.resolve(".tmp/upload123/content"));
        install(1, 1, "index.html", "v1");

        storage.prepare();

        assertThat(children(root.resolve(".tmp"))).isEmpty();
        assertThat(storage.exists(1, 1)).isTrue();
    }

    private StagedRelease stage(byte[] upload) throws IOException {
        return storage.stage(new ByteArrayInputStream(upload));
    }

    private void install(long siteId, int number, String... namesAndContents) throws IOException {
        try (StagedRelease staged = stage(zip(namesAndContents))) {
            storage.install(staged, siteId, number);
        }
    }

    private static List<String> children(Path directory) {
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.map(path -> path.getFileName().toString()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String permissions(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }
}
