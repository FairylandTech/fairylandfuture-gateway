package com.fairylandfuture.gateway.interfaces.web.security;

import io.swagger.v3.oas.models.OpenAPI;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.stereotype.Component;

/**
 * 在 API 文档里标出只有管理员能用的接口。直接使用 AccessInterceptor 的规则,保证与实际权限一致。
 */
@Component
class AdminOnlyOperations implements OpenApiCustomizer {

    @Override
    public void customise(OpenAPI api) {
        api.getPaths().forEach((pattern, path) -> path.readOperationsMap().forEach((method, operation) -> {
            if (!AccessInterceptor.allowed(method.name(), pattern)) {
                String description = operation.getDescription();
                operation.setDescription("**需要管理员权限。**" + (description == null ? "" : description));
            }
        }));
    }
}
