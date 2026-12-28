package com.fairylandfuture.gateway.interfaces;

import com.fairylandfuture.gateway.application.contract.result.upstream.UpstreamResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpMethod;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * WebLayerTest 重复了 application.yml 里的几项设置。两边不一样时,这个模块的测试验证的就不是正式运行时的行为。
 */
class WebLayerSettingsTest extends WebLayerTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{\\w+:(.*)}");

    /**
     * application.yml 在另一个模块里,只能按路径读取。从模块目录和项目根目录运行时都能找到。
     */
    @Test
    void settingsMatchApplicationYml() {
        Path yml = Stream.of("../gateway-bootstrap", "gateway-bootstrap")
                .map(module -> Path.of(module, "src/main/resources/application.yml"))
                .filter(Files::exists).findFirst().orElse(null);
        assumeThat(yml).as("只有这个模块的源码时不检查").isNotNull();
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(new FileSystemResource(yml));
        Properties production = factory.getObject();

        String[] settings = WebLayerTest.class.getAnnotation(SpringBootTest.class).properties();
        assertThat(settings).isNotEmpty().allSatisfy(setting -> {
            String name = setting.substring(0, setting.indexOf('='));
            String value = production.getProperty(name);
            assertThat(value).as("application.yml 里没有 " + name).isNotNull();
            // 可以用环境变量修改的设置,这里固定为默认值
            Matcher placeholder = PLACEHOLDER.matcher(value);
            assertThat(setting).isEqualTo(name + "=" + (placeholder.matches() ? placeholder.group(1) : value));
        });
    }

    /**
     * spring.jackson.deserialization.fail-on-unknown-properties:字段名写错时报错,而不是悄悄忽略。
     */
    @Test
    void unknownFieldsAreRejected() {
        assertThat(call(HttpMethod.POST, "/api/v1/upstreams", """
                {"name":"a","targets":["a:80"],"target":"a:80"}""")).hasStatus(400).bodyText()
                .contains("\"BAD_REQUEST\"");
        verifyNoInteractions(upstreams);
    }

    /**
     * spring.jackson.mapper.sort-properties-alphabetically:按字段的声明顺序输出。
     */
    @Test
    void fieldsKeepTheirDeclaredOrder() {
        given(upstreams.get(7)).willReturn(new UpstreamResult(7, "web", List.of("web:80")));

        assertThat(text(call(HttpMethod.GET, "/api/v1/upstreams/7", null))).startsWith("""
                {"code":200,"message":"成功","data":{"id":7,"name":"web","targets":["web:80"]},"traceId":""");
    }
}
