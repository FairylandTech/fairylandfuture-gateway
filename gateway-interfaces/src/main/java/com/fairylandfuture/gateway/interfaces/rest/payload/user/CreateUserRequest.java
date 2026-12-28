package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.common.enums.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

/**
 * 新建用户。
 */
@Getter
@Setter
public class CreateUserRequest {

    @NotNull
    @Pattern(regexp = "[a-z0-9][a-z0-9._-]{0,62}", message = "只能包含小写字母、数字和 . _ -,最长 63 个字符")
    @Schema(description = "用户名,不能重复", example = "alice")
    private String name;
    @NotNull
    @Schema(description = "ADMIN 管理员,USER 普通用户")
    private UserRole role;
}
