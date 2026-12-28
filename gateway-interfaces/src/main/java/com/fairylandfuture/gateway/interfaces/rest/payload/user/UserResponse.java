package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.application.contract.result.user.UserResult;
import com.fairylandfuture.gateway.common.enums.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.time.Instant;

/**
 * 用户。
 */
@Getter
@AllArgsConstructor
public class UserResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "用户名")
    private final String name;
    @Schema(description = "ADMIN 管理员,USER 普通用户")
    private final UserRole role;
    @Schema(description = "是否启用")
    private final boolean enabled;
    @Schema(description = "创建时间")
    private final Instant createdAt;

    public static UserResponse of(UserResult user) {
        return new UserResponse(user.getId(), user.getName(), user.getRole(), user.isEnabled(), user.getCreatedAt());
    }
}
