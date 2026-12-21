package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.ApiKeyServiceApplication;
import com.fairylandfuture.gateway.application.service.UserServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.*;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 只有管理员可以访问,由 AccessInterceptor 保证。
 */
@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
@Tag(name = "用户", description = "用户和他们的 API Key")
class UserController {

    private final UserServiceApplication users;
    private final ApiKeyServiceApplication keys;

    @Operation(summary = "用户列表")
    @GetMapping
    Response<List<UserResponse>> list() {
        return Response.success(users.list().stream().map(UserResponse::of).toList());
    }

    @Operation(summary = "查看用户")
    @GetMapping("/{userId}")
    Response<UserResponse> get(@PathVariable long userId) {
        return Response.success(UserResponse.of(users.get(userId)));
    }

    /**
     * 新用户没有密钥,需要再调用 {@link #createKey} 为他创建。
     */
    @Operation(summary = "新建用户", description = "新用户没有密钥,需要再为他创建 API Key。")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Response<UserResponse> create(@Valid @RequestBody CreateUserRequest request) {
        return Response.created(UserResponse.of(users.create(request.getName(), request.getRole())));
    }

    @Operation(summary = "修改用户", description = "修改角色,或停用、启用。内置管理员不能停用或降级。")
    @PutMapping("/{userId}")
    Response<UserResponse> update(@PathVariable long userId, @Valid @RequestBody UpdateUserRequest request) {
        return Response.success(UserResponse.of(users.update(userId, request.getRole(), request.getEnabled())));
    }

    @Operation(summary = "删除用户", description = "名下还有站点时不能删除。")
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long userId) {
        users.delete(userId);
    }

    @Operation(summary = "用户的 API Key 列表")
    @GetMapping("/{userId}/api-keys")
    Response<List<ApiKeyResponse>> listKeys(@PathVariable long userId) {
        users.get(userId);
        return Response.success(keys.list(userId).stream().map(ApiKeyResponse::of).toList());
    }

    @Operation(summary = "为用户创建 API Key", description = "完整的密钥只返回这一次。")
    @PostMapping("/{userId}/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    Response<CreatedApiKeyResponse> createKey(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                              @PathVariable long userId,
                                              @Valid @RequestBody ApiKeyRequest request) {
        users.get(userId);
        return Response.created(CreatedApiKeyResponse.of(
                keys.create(caller, userId, request.getName(), request.getExpiresAt())));
    }
}
