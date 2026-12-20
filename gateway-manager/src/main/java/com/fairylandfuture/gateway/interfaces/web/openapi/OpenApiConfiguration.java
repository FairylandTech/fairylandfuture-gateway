package com.fairylandfuture.gateway.interfaces.web.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * API 文档的公共部分。每个接口和字段的说明写在控制器和 payload 的注解里。
 */
@Configuration
class OpenApiConfiguration {

    private static final String SECURITY = "API Key";
    /**
     * 文档里的显示顺序。
     */
    private static final List<String> TAGS = List.of("总览", "站点", "站点域名", "访问密钥", "发布版本", "证书", "后端", "API Key", "用户", "系统");
    private static final Map<String, String> RESPONSE_FIELDS = Map.of(
            "code", "与 HTTP 状态码相同",
            "message", "成功时为“成功”,出错时为原因",
            "data", "返回的内容,出错时为 null",
            "traceId", "用来在日志里查找这次请求,与响应头 X-Trace-Id 相同",
            "errorCode", "机器可读的错误码,只在出错时有。含义见文档开头",
            "details", "错误的结构化详情,只在部分错误里有。内容见文档开头");

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info().title("FairylandFuture Gateway 管理 API").version("v1").description("""
                        所有接口都需要 API Key,点击 Authorize 填写后可以直接调用。**调用的是真实的网关,修改会立即生效。**

                        | 状态码 | 含义 |
                        |--------|------|
                        | `400` | JSON 格式错误或有不认识的字段 |
                        | `401` | 密钥缺失、错误、已过期,或用户已停用 |
                        | `403` | 需要管理员权限 |
                        | `404` | 不存在,或是他人的站点 |
                        | `409` | 与当前状态冲突,如域名已被占用、后端正在使用 |
                        | `413` | 上传的 zip 过大 |
                        | `422` | 内容不合法,或 Kong 校验未通过 |
                        | `500` | 内部错误。用返回的 `traceId` 查 manager 日志 |
                        | `503` | Kong 未响应,修改已回滚;或等待其他修改超过 30 秒,修改没有执行。都可以稍后重试 |

                        出错时用 `errorCode` 判断原因,不要匹配 `message`,它的文字可能会改。以后可能增加新的错误码。

                        | errorCode | 状态码 | 含义和 details 的内容 |
                        |-----------|--------|-----------------------|
                        | `DOMAIN_CONFLICT` | `409` | 域名已被占用或保留给管理 API。`domains`:冲突的域名 |
                        | `DOMAIN_INVALID` | `422` | 域名格式不正确。`domains`:有问题的域名 |
                        | `DOMAIN_LIMIT_EXCEEDED` | `422` | 超过单个站点的域名上限。`limit`:上限,`count`:修改后的数量 |
                        | `DOMAIN_NOT_FOUND` | `404` | 域名不在这个站点里。`domains`:这些域名 |
                        | `SITE_NOT_FOUND` | `404` | 站点不存在,或是他人的站点 |
                        | `UPSTREAM_NOT_FOUND` | `422` | 规则里的后端不存在。`upstream`:后端的名称 |
                        | `EXTERNAL_REF_CONFLICT` | `409` | externalRef 重复。`siteId`:已有站点的编号,`externalRef`:重复的值 |
                        | `RETRY_COOLDOWN` | `409` | 证书还不能重试。`retryAt`:可以重试的时间 |
                        | `NO_FAILED_CERTIFICATE` | `409` | 没有失败的证书 |
                        | `PACKAGE_TOO_LARGE` | `413` `422` | zip 超过大小(413),或解压后的大小、文件数(422)超过上限。`maxUploadBytes`、`maxExtractedBytes` 或 `maxFiles`:上限 |
                        | `PACKAGE_INVALID` | `422` | zip 损坏、没有 index.html,或含有不允许的路径、符号链接等 |
                        | `STATIC_RULE_REQUIRED` | `409` | 站点没有 STATIC 规则,不能上传 |
                        | `RELEASE_NOT_FOUND` | `404` | 版本不存在 |
                        | `KONG_REJECTED` | `422` | Kong 校验未通过,修改已回滚 |
                        | `KONG_UNAVAILABLE` | `503` | Kong 未响应,修改已回滚,可以重试 |
                        | `CHANGE_QUEUE_TIMEOUT` | `503` | 修改依次执行,等待其他修改超过 30 秒,这次修改没有执行,可以重试。`maxWaitSeconds`:等待的上限 |
                        | `VALIDATION_FAILED` | `422` | 其他内容不合法的情况 |
                        | `CONFLICT` | `409` | 其他冲突,如名称重复 |
                        | `BAD_REQUEST` `UNAUTHORIZED` `FORBIDDEN` `NOT_FOUND` `METHOD_NOT_ALLOWED` `UNSUPPORTED_MEDIA_TYPE` `INTERNAL_ERROR` | 与名称对应 | 通用错误 |
                        """))
                // 相对地址:经过 Kong 时,manager 看到的协议和端口与浏览器的不同
                .servers(List.of(new Server().url("/")))
                .components(new Components().addSecuritySchemes(SECURITY, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").description("管理 API 的密钥,以 gwk_ 开头")))
                .addSecurityItem(new SecurityRequirement().addList(SECURITY));
    }

    /**
     * 返回格式 Response 在 gateway-common 模块里,不依赖文档的注解,所以在这里说明。
     */
    @Bean
    OpenApiCustomizer commonResponses() {
        return api -> {
            api.getComponents().getSchemas().forEach((name, schema) -> {
                if (name.startsWith("Response")) {
                    describe(schema);
                }
            });
            api.getPaths().values().stream().flatMap(path -> path.readOperations().stream())
                    .forEach(operation -> operation.getResponses().setDefault(new ApiResponse()
                            .description("出错。格式与成功时相同,data 为 null,原因在 errorCode 和 message 里。状态码的含义见文档开头")));
            api.getTags().sort(Comparator.comparingInt((Tag tag) -> TAGS.indexOf(tag.getName())));
        };
    }

    private static void describe(Schema<?> response) {
        response.getProperties().forEach((name, property) -> property.setDescription(RESPONSE_FIELDS.get(name)));
    }
}
