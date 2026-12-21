package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.service.SystemServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.system.SystemStatusResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "系统", description = "运行状态和操作日志")
class SystemController {

    private final SystemServiceApplication service;

    @GetMapping("/healthz")
    String health() {
        return "ok";
    }

    @Operation(summary = "系统状态")
    @GetMapping("/api/v1/system/status")
    Response<SystemStatusResponse> status() {
        return Response.success(SystemStatusResponse.of(service.status()));
    }
}
