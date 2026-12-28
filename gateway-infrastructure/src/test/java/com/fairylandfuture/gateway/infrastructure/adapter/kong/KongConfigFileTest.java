package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.fairylandfuture.gateway.common.exception.ProxyFileException;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KongConfigFileTest {

    @TempDir
    private Path dir;
    private Path kongYml;
    private KongConfigFile file;

    private static KongConfigFile fileAt(Path path) {
        GatewayProperties properties = new GatewayProperties();
        properties.setKongConfigFile(path);
        return new KongConfigFile(properties);
    }

    @BeforeEach
    void locate() {
        kongYml = dir.resolve("kong.yml");
        file = fileAt(kongYml);
    }

    @Test
    void writesTextAsUtf8() throws IOException {
        file.write("name: 测试\n");
        assertThat(Files.readAllBytes(kongYml)).isEqualTo("name: 测试\n".getBytes(StandardCharsets.UTF_8));
    }

    /**
     * kong.yml 里有证书私钥和访问密钥。
     */
    @Test
    void fileIsReadableOnlyByOwner() throws IOException {
        file.write("a: 1\n");
        assertThat(permissions()).isEqualTo("rw-------");
    }

    /**
     * 原来的文件可能是部署时手工放的,权限比较宽。
     */
    @Test
    void replacingFileReadableByOthersMakesItPrivate() throws IOException {
        Files.writeString(kongYml, "old\n");
        Files.setPosixFilePermissions(kongYml, PosixFilePermissions.fromString("rw-r--r--"));

        file.write("a: 1\n");

        assertThat(permissions()).isEqualTo("rw-------");
        assertThat(kongYml).hasContent("a: 1\n");
    }

    /**
     * 换掉的是整个文件,不是在原来的文件里改写:正在读的 Kong 和断电后的磁盘上,要么是完整的旧配置,要么是完整的新配置。
     * 硬链接指向原来的文件,原地改写的话它的内容会跟着变。
     */
    @Test
    void replacesTheFileInsteadOfRewritingIt() throws IOException {
        String old = "old: 1\n".repeat(100);
        file.write(old);
        Path link = Files.createLink(dir.resolve("link"), kongYml);

        file.write("new: 2\n");

        assertThat(link).hasContent(old);
        assertThat(kongYml).hasContent("new: 2\n");
    }

    @Test
    void leavesNoTemporaryFiles() throws IOException {
        file.write("a: 1\n");
        file.write("b: 2\n");
        assertThat(entries()).containsExactly(kongYml);
    }

    @Test
    void missingDirectoryIsReported() {
        Path missing = dir.resolve("missing/kong.yml");
        assertThatThrownBy(() -> fileAt(missing).write("a: 1\n"))
                .isInstanceOf(ProxyFileException.class)
                .hasMessage("写入 " + missing + " 失败")
                .hasCauseInstanceOf(IOException.class);
    }

    /**
     * 临时文件写好了,但换不上去。
     */
    @Test
    void failedReplacementIsReportedAndCleanedUp() throws IOException {
        Path blocker = Files.createDirectories(kongYml.resolve("blocker")); // 不为空的目录不能被文件替换

        assertThatThrownBy(() -> file.write("a: 1\n"))
                .isInstanceOf(ProxyFileException.class)
                .hasMessage("写入 " + kongYml + " 失败")
                .hasCauseInstanceOf(IOException.class);

        assertThat(entries()).as("不留下临时文件").containsExactly(kongYml);
        assertThat(blocker).isDirectory();
    }

    @Test
    void containsComparesTheWholeText() {
        assertThat(file.contains("a: 1\n")).as("文件还不存在").isFalse();

        file.write("name: 测试\n");

        assertThat(file.contains("name: 测试\n")).isTrue();
        assertThat(file.contains("name: 测试\n\n")).isFalse();
        assertThat(file.contains("name: 测试")).isFalse();
        assertThat(file.contains("")).isFalse();
    }

    private String permissions() throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(kongYml));
    }

    private List<Path> entries() throws IOException {
        try (var files = Files.list(dir)) {
            return files.toList();
        }
    }
}
