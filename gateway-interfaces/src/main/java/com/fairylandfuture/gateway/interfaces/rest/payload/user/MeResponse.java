package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.common.enums.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 当前用户。
 */
@Getter
@AllArgsConstructor
public class MeResponse {

    @Schema(description = "编号")
    private final long id;
    @Schema(description = "用户名")
    private final String name;
    @Schema(description = "ADMIN 管理员,USER 普通用户")
    private final UserRole role;

    public static MeResponse of(CurrentUser caller) {
        return new MeResponse(caller.getUserId(), caller.getName(), caller.getRole());
    }
}
