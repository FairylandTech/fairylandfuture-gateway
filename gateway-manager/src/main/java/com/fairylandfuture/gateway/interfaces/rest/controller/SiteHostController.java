package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.SiteHostServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.AddDomainsRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.DomainBindResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.MoveDomainsRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.SiteResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 单独增加、移除和移动域名。与 SiteController 的修改站点不同,不用提交站点的全部内容。
 */
@RestController
@RequestMapping("/api/v1/sites/{siteId}/domains")
@RequiredArgsConstructor
@Tag(name = "站点域名", description = "单独增加、移除和移动域名,不影响站点的其他设置。可以并发调用和重试")
class SiteHostController {

    private final SiteHostServiceApplication service;

    @Operation(summary = "增加域名", description = """
            逐个返回结果,顺序与请求相同。一个域名不能使用时,不影响其他域名,状态码仍是 200。
            增加后超过单个站点的上限(默认 1000)时,全部不增加,返回 422,errorCode 为 DOMAIN_LIMIT_EXCEEDED。
            重复调用是安全的,已经增加的域名返回 exists。""")
    @PostMapping
    Response<List<DomainBindResponse>> add(@PathVariable long siteId, @Valid @RequestBody AddDomainsRequest request) {
        return Response.success(
                service.add(siteId, request.getDomains()).stream().map(DomainBindResponse::of).toList());
    }

    @Operation(summary = "移除域名", description = """
            立即停止访问,站点的其他域名不受影响。域名不在站点里时也返回 204,所以可以重复调用。
            可以移除最后一个域名,站点和已发布的文件保留。
            证书默认保留 7 天,期间同一用户重新绑定这个域名时直接使用。""")
    @DeleteMapping("/{domain}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void remove(@PathVariable long siteId, @PathVariable String domain) {
        service.remove(siteId, domain);
    }

    @Operation(summary = "把域名移到另一个站点", description = """
            一次生效,中间没有无法访问的时段,证书一起保留。返回目标站点。
            只要有一个域名不在当前站点里,就全部不移动,返回 404,errorCode 为 DOMAIN_NOT_FOUND。
            已经在目标站点里的域名视为完成,所以可以重复调用。""")
    @PostMapping("/move")
    Response<SiteResponse> move(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable long siteId,
                                @Valid @RequestBody MoveDomainsRequest request) {
        return Response.success(SiteResponse.of(
                service.move(caller, siteId, request.getTargetSiteId(), request.getDomains())));
    }
}
