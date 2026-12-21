package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.ApiKeyServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.ApiKeyRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.ApiKeyResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.CreatedApiKeyResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.user.MeResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 管理自己的 API Key。管理员可以删除任何人的。
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "API Key", description = "调用管理 API 用的密钥")
class ApiKeyController {

    private final ApiKeyServiceApplication service;

    @Operation(summary = "当前用户")
    @GetMapping("/api/v1/me")
    Response<MeResponse> me(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller) {
        return Response.success(MeResponse.of(caller));
    }

    @Operation(summary = "自己的 API Key 列表")
    @GetMapping("/api/v1/api-keys")
    Response<List<ApiKeyResponse>> list(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller) {
        return Response.success(service.list(caller.getUserId()).stream().map(ApiKeyResponse::of).toList());
    }

    @Operation(summary = "为自己创建 API Key", description = "完整的密钥只返回这一次。")
    @PostMapping("/api/v1/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    Response<CreatedApiKeyResponse> create(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                           @Valid @RequestBody ApiKeyRequest request) {
        return Response.created(CreatedApiKeyResponse.of(
                service.create(caller, caller.getUserId(), request.getName(), request.getExpiresAt())));
    }

    @Operation(summary = "删除 API Key", description = "立即失效。管理员可以删除任何人的。")
    @DeleteMapping("/api/v1/api-keys/{keyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable long keyId) {
        service.delete(caller, keyId);
    }
}
