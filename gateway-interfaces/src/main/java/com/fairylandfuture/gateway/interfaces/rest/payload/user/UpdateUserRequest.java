package com.fairylandfuture.gateway.interfaces.rest.payload.user;

import com.fairylandfuture.gateway.common.enums.UserRole;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

/**
 * 修改用户的角色,或停用、启用。
 */
@Getter
@Setter
public class UpdateUserRequest {

    @NotNull
    @Schema(description = "ADMIN 管理员,USER 普通用户")
    private UserRole role;
    @NotNull
    @Schema(description = "是否启用。停用后,该用户的全部 API Key 立即失效,站点继续运行")
    private Boolean enabled;
}
