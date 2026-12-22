package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.OverviewApplicationService;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.overview.OverviewResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/**
 * 普通用户也可以访问,只统计他自己的站点。按所有者过滤在应用层完成。
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "总览", description = "站点、域名、后端和证书的数量")
class OverviewController {

    private final OverviewApplicationService service;

    @Operation(summary = "总览", description = """
            站点、域名、后端的数量,以及证书按状态的数量。管理员得到整个网关的,普通用户得到自己站点的。
            不包含管理域名的证书,它在系统状态里。""")
    @GetMapping("/api/v1/overview")
    Response<OverviewResponse> overview(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller) {
        return Response.success(OverviewResponse.of(service.overview(caller)));
    }
}
