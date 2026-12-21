package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.service.SiteKeyServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.CreatedSiteKeyResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.SiteKeyRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.SiteKeyResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 站点的访问密钥,给访问网站接口的调用方使用。管理 API 自己的密钥见 ApiKeyController。
 */
@RestController
@RequestMapping("/api/v1/sites/{siteId}/keys")
@RequiredArgsConstructor
@Tag(name = "访问密钥", description = "调用方访问站点里 requireKey 为 true 的规则时使用。不能用来调用管理 API")
class SiteKeyController {

    private final SiteKeyServiceApplication service;

    @Operation(summary = "访问密钥列表")
    @GetMapping
    Response<List<SiteKeyResponse>> list(@PathVariable long siteId) {
        return Response.success(service.list(siteId).stream().map(SiteKeyResponse::of).toList());
    }

    @Operation(summary = "创建访问密钥", description = "完整的密钥只返回这一次。")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Response<CreatedSiteKeyResponse> create(@PathVariable long siteId, @Valid @RequestBody SiteKeyRequest request) {
        return Response.created(CreatedSiteKeyResponse.of(service.create(siteId, request.getName())));
    }

    @Operation(summary = "删除访问密钥", description = "使用它的调用方立即无法访问。")
    @DeleteMapping("/{keyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long siteId, @PathVariable long keyId) {
        service.delete(siteId, keyId);
    }
}
