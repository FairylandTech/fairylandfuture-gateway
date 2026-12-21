package com.fairylandfuture.gateway;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * deploy 下的 local、dev、prod 各有一份配置,检查应该相同的部分没有改漏。
 */
class DeployFilesTest {

    private static final List<String> TARGETS = List.of("local", "dev", "prod");

    /**
     * Maven 在模块目录里运行测试,IDE 可能在项目根目录里运行。
     */
    private static Path deploy() {
        return Stream.of(Path.of("../deploy"), Path.of("deploy")).filter(Files::isDirectory).findFirst().orElseThrow();
    }

    private static String read(String target, String file) throws IOException {
        return Files.readString(deploy().resolve(target).resolve(file));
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
}
