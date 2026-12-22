package com.fairylandfuture.gateway;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * deploy 下的 local、dev、prod 各有一份配置和脚本,检查应该相同的部分没有改漏。
 */
class DeployFilesTest {

    private static final List<String> TARGETS = List.of("local", "dev", "prod");

    /**
     * 项目根目录。Maven 在模块目录里运行测试,IDE 可能在项目根目录里运行。
     */
    private static Path root() {
        return Stream.of(Path.of(".."), Path.of("")).filter(path -> Files.isDirectory(path.resolve("deploy")))
                .findFirst().orElseThrow();
    }

    private static Path deployed(String target, String file) {
        return root().resolve("deploy").resolve(target).resolve(file);
    }

    private static String read(String target, String file) throws IOException {
        return Files.readString(deployed(target, file));
    }

    private static List<String> images(String target) throws IOException {
        return read(target, "docker-compose.yml").lines().map(String::strip)
                .filter(line -> line.matches("image: (kong|nginx|postgres):.*")).sorted().toList();
    }

    @Test
    void nginxConfigsAreTheSame() throws IOException {
        String dev = read("dev", "nginx/default.conf");
        for (String target : TARGETS) {
            assertThat(read(target, "nginx/default.conf")).as(target).isEqualTo(dev);
        }
    }

    @Test
    void usesTheSameImages() throws IOException {
        List<String> dev = images("dev");
        assertThat(dev).hasSize(3);
        for (String target : TARGETS) {
            assertThat(images(target)).as(target).isEqualTo(dev);
        }
    }

    /**
     * 生产服务器上只有 deploy/prod,不能引用 deploy/dev 的脚本,所以各放一份。
     */
    @Test
    void backupScriptsAreTheSame() throws IOException {
        for (String script : List.of("lib.sh", "backup.sh", "restore.sh")) {
            assertThat(read("prod", script)).as(script).isEqualTo(read("dev", script));
        }
        for (String script : List.of("start.sh", "backup.sh", "restore.sh")) {
            assertThat(deployed("prod", script)).as(script).isExecutable();
        }
    }

    /**
     * 备份脚本和 Dockerfile 用 sed 读取第一行的版本,改了格式就读不到。
     */
    @Test
    void schemaVersionIsOnTheFirstLine() throws IOException {
        Path schema = root().resolve("gateway-infrastructure/src/main/resources/schema.sql");
        assertThat(Files.readAllLines(schema).getFirst()).matches("-- 表结构版本:[0-9]+");
    }
}
