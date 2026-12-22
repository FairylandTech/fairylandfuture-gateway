package com.fairylandfuture.gateway.infrastructure.adapter.storage;

import com.fairylandfuture.gateway.common.enums.ErrorCode;
import com.fairylandfuture.gateway.common.exception.DomainException;
import com.fairylandfuture.gateway.common.exception.DomainException.Type;
import org.assertj.core.api.ThrowableAssertAlternative;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.fairylandfuture.gateway.infrastructure.adapter.storage.Zips.file;
import static com.fairylandfuture.gateway.infrastructure.adapter.storage.Zips.symlink;
import static com.fairylandfuture.gateway.infrastructure.adapter.storage.Zips.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * 上传的 zip 来自外部:文件名、大小和数量都要检查,不合格的整个拒绝。
 */
class ReleaseArchiveTest {

    @TempDir
    Path temp;
    private ReleaseArchive archive;
    private Path target;

    /**
     * 第一个是 index.html,后面是 1.txt、2.txt……一共 files 个文件。
     */
    private static byte[] zipOfFiles(int files) {
        String[] entries = new String[files * 2];
        for (int i = 0; i < files; i++) {
            entries[i * 2] = i == 0 ? "index.html" : i + ".txt";
            entries[i * 2 + 1] = "x";
        }
        return zip(entries);
    }

    /**
     * index.html 加上 directories 个空目录。
     */
    private static byte[] zipOfDirectories(int directories) {
        List<Zips.Entry> entries = new ArrayList<>(List.of(file("index.html", "x")));
        for (int i = 1; i <= directories; i++) {
            entries.add(file(i + "/", ""));
        }
        return zip(entries);
    }

    @BeforeEach
    void createArchive() {
        archive = new ReleaseArchive(StorageSettings.in(temp.resolve("sites")));
    }

    /**
     * 每次解压到一个新的空目录。
     */
    private ReleaseArchive.Content extract(byte[] zip) throws IOException {
        Path file = Files.write(temp.resolve("upload.zip"), zip);
        target = Files.createTempDirectory(temp, "content");
        return archive.extract(file, target);
    }

    /**
     * 都是 422。超过上限的用 PACKAGE_TOO_LARGE,调用方可以从 details 里读到上限。
     */
    private ThrowableAssertAlternative<DomainException> assertRejected(byte[] zip, ErrorCode code) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(() -> extract(zip)).satisfies(e -> {
            assertThat(e.getType()).as(e.getMessage()).isEqualTo(Type.INVALID);
            assertThat(e.getCode()).as(e.getMessage()).isEqualTo(code);
        });
    }

    /**
     * 解压目录以外没有多出任何文件。
     */
    private void assertNothingEscaped() throws IOException {
        try (Stream<Path> paths = Files.walk(temp)) {
            assertThat(paths.filter(path -> !path.startsWith(target)))
                    .containsExactlyInAnyOrder(temp, temp.resolve("upload.zip"));
        }
        assertThat(Path.of("/etc/evil.txt")).doesNotExist();
    }

    @Test
    void extractsFilesAndDirectories() throws IOException {
        ReleaseArchive.Content content = extract(zip("index.html", "v1", "assets/app.js", "js", "empty/", ""));

        assertThat(content.getSize()).as("解压后的总字节数").isEqualTo(4);
        assertThat(content.getFileCount()).as("目录不算文件").isEqualTo(2);
        assertThat(target.resolve("index.html")).hasContent("v1");
        assertThat(target.resolve("assets/app.js")).hasContent("js");
        assertThat(target.resolve("empty")).isEmptyDirectory();
    }

    // ---------- 不合格的 zip ----------

    @ParameterizedTest
    @ValueSource(strings = {"../evil.txt", "a/../../evil.txt", "/etc/evil.txt", "a//b.txt", "./a.txt", "a/./b.txt",
            "a\\..\\..\\evil.txt", "a/b\\c.txt", "a\nb.txt"})
    void rejectsUnsafePath(String name) throws IOException {
        assertRejected(zip("index.html", "x", name, "evil"), ErrorCode.PACKAGE_INVALID)
                // 压缩库写入时会把不含 / 的名称里的反斜杠换成 /,消息里是换过之后的名称
                .satisfies(e -> assertThat(e.getMessage().replace('\\', '/'))
                        .isEqualTo(("zip 中有不允许的路径:" + name).replace('\\', '/')))
                .satisfies(e -> assertThat(e.getDetails()).isEmpty());
        assertNothingEscaped();
    }

    @Test
    void rejectsTooLongFileName() throws IOException {
        assertRejected(zip("index.html", "x", "a".repeat(256), "x"), ErrorCode.PACKAGE_INVALID);
        assertRejected(zip("index.html", "x", "a/".repeat(3000) + "a", "x"), ErrorCode.PACKAGE_INVALID);
        // 文件系统按字节限制文件名的长度:一个汉字占 3 个字节
        assertRejected(zip("index.html", "x", "文".repeat(86), "x"), ErrorCode.PACKAGE_INVALID);

        assertThat(extract(zip("index.html", "x", "a".repeat(255), "x")).getFileCount()).isEqualTo(2);
    }

    @Test
    void rejectsSymlink() throws IOException {
        assertRejected(zip(List.of(file("index.html", "x"), symlink("link", "/etc/passwd"))), ErrorCode.PACKAGE_INVALID)
                .withMessage("zip 中不能包含符号链接:link");
        assertThat(target.resolve("link")).doesNotExist();
        assertNothingEscaped();
    }

    @Test
    void rejectsDuplicatePath() {
        assertRejected(zip("index.html", "a", "x", "1", "x", "2"), ErrorCode.PACKAGE_INVALID)
                .withMessage("zip 中有重复的路径:x");
        assertRejected(zip("index.html", "a", "x", "1", "x/y", "2"), ErrorCode.PACKAGE_INVALID)
                .as("同一个名字既是文件又是目录").withMessage("zip 中有重复的路径:x");
        assertRejected(zip("index.html", "a", "x/y", "1", "x", "2"), ErrorCode.PACKAGE_INVALID)
                .withMessage("zip 中有重复的路径:x");
    }

    @Test
    void explainsWrongRootDirectory() {
        assertRejected(zip("dist/index.html", "x"), ErrorCode.PACKAGE_INVALID)
                .withMessageContaining("index.html 应在 zip 的根目录,现在位于 dist/index.html");
        assertRejected(zip("readme.txt", "x"), ErrorCode.PACKAGE_INVALID).withMessage("zip 的根目录没有 index.html");
        assertRejected(zip("a/b/index.html", "x"), ErrorCode.PACKAGE_INVALID)
                .as("只提示多压了一层目录的情况").withMessage("zip 的根目录没有 index.html");
        assertRejected(zip("index.html/", ""), ErrorCode.PACKAGE_INVALID)
                .as("名为 index.html 的目录不算").withMessage("zip 的根目录没有 index.html");
    }

    @Test
    void rejectsBrokenArchive() {
        byte[] zip = zip("index.html", "v2", "a.txt", "x".repeat(5000));
        String broken = "zip 文件已损坏或格式不正确";

        assertRejected(new byte[0], ErrorCode.PACKAGE_INVALID).withMessage(broken);
        assertRejected("not a zip".getBytes(StandardCharsets.UTF_8), ErrorCode.PACKAGE_INVALID).withMessage(broken);
        assertRejected(Arrays.copyOf(zip, zip.length / 2), ErrorCode.PACKAGE_INVALID).withMessage(broken);
        assertRejected(Arrays.copyOf(zip, zip.length - 30), ErrorCode.PACKAGE_INVALID)
                .as("只缺末尾的目录").withMessage(broken);
    }

    // ---------- 大小和数量的上限 ----------

    /**
     * 高压缩比的 zip 很小,解压出来很大。按实际写入的字节数计算,不相信 zip 里声明的大小。
     */
    @Test
    void limitsExtractedSize() throws IOException {
        byte[] bomb = zip("index.html", "x", "big.txt", "0".repeat(3_000_000));
        assertThat(bomb.length).isLessThan(10_000);

        assertRejected(bomb, ErrorCode.PACKAGE_TOO_LARGE).withMessage("解压后超过 2 MB")
                .satisfies(e -> assertThat(e.getDetails())
                        .isEqualTo(Map.of("maxExtractedBytes", StorageSettings.MAX_EXTRACTED)));
        assertRejected(zip("index.html", "x", "a.txt", "0".repeat(1_500_000), "b.txt", "0".repeat(1_500_000)),
                ErrorCode.PACKAGE_TOO_LARGE).as("几个文件合起来超过上限");

        String half = "0".repeat((int) StorageSettings.MAX_EXTRACTED / 2);
        assertThat(extract(zip("index.html", half, "a.txt", half)).getSize()).as("正好等于上限")
                .isEqualTo(StorageSettings.MAX_EXTRACTED);
    }

    @Test
    void limitsNumberOfFilesAndDirectories() throws IOException {
        assertRejected(zipOfFiles(11), ErrorCode.PACKAGE_TOO_LARGE).withMessage("文件数量超过 10")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("maxFiles", StorageSettings.MAX_FILES)));
        assertRejected(zipOfDirectories(11), ErrorCode.PACKAGE_TOO_LARGE).withMessage("目录数量超过 10")
                .satisfies(e -> assertThat(e.getDetails()).isEqualTo(Map.of("maxFiles", StorageSettings.MAX_FILES)));

        assertThat(extract(zipOfFiles(10)).getFileCount()).isEqualTo(10);
        assertThat(extract(zipOfDirectories(10)).getFileCount()).as("目录和文件分别计数").isEqualTo(1);
    }

    // ---------- 自动加入的文件 ----------

    @Test
    void ignoresMacMetadata() throws IOException {
        ReleaseArchive.Content content = extract(
                zip("index.html", "x", "__MACOSX/._index.html", "m", ".DS_Store", "m", "a/.DS_Store", "m"));

        assertThat(content.getFileCount()).isEqualTo(1);
        assertThat(content.getSize()).isEqualTo(1);
        try (Stream<Path> files = Files.list(target)) {
            assertThat(files).containsExactly(target.resolve("index.html"));
        }
    }

    /**
     * 这些文件不占文件数量的名额:macOS 给每个文件都配一个 __MACOSX 里的文件。
     */
    @Test
    void macMetadataDoesNotCountTowardsLimits() throws IOException {
        List<Zips.Entry> entries = new ArrayList<>();
        for (int i = 0; i < StorageSettings.MAX_FILES; i++) {
            String name = i == 0 ? "index.html" : i + ".txt";
            entries.add(file(name, "x"));
            entries.add(file("__MACOSX/._" + name, "m"));
        }

        assertThat(extract(zip(entries)).getFileCount()).isEqualTo(StorageSettings.MAX_FILES);
    }
}
