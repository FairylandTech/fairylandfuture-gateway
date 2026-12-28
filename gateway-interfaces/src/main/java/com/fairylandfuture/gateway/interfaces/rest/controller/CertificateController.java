package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.command.CertificateQuery;
import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.CertificateApplicationService;
import com.fairylandfuture.gateway.common.enums.CertificateState;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.certificate.CertificateResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.certificate.SiteCertificateResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "证书", description = "每个域名一张证书,自动签发和续期")
class CertificateController {

    private final CertificateApplicationService service;

    /**
     * 普通用户也可以访问,只返回他自己站点的。按所有者过滤在应用层完成。
     */
    @Operation(summary = "全部站点的证书", description = """
            跨站点查询,每个域名一条,新绑定的域名在前。管理员得到全部站点的,普通用户得到自己站点的。
            不包含管理域名的证书,它在系统状态里。翻页时把上一页最后一条的 id 传给 before。""")
    @GetMapping("/api/v1/certificates")
    Response<List<SiteCertificateResponse>> search(
            @RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
            @Parameter(description = "只返回这种状态的证书,不传时不限制")
            @RequestParam(required = false) CertificateState state,
            @Parameter(description = "为 true 时只返回需要处理的:FAILED、EXPIRED,或 lastError 有值")
            @RequestParam(defaultValue = "false") boolean attention,
            @Parameter(description = "只返回域名里包含这段内容的证书,不区分大小写。国际化域名按 punycode 匹配")
            @RequestParam(required = false) String q,
            @Parameter(description = "只返回编号小于它的记录。翻页时填写上一页最后一条的 id,不传时从最新的开始",
                    schema = @Schema(type = "integer", format = "int64"))
            @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
            @Parameter(description = "返回的条数,最多 500")
            @RequestParam(defaultValue = "100") int limit) {
        CertificateQuery query = CertificateQuery.builder()
                .state(state).attention(attention).keyword(q).before(before).limit(limit).build();
        return Response.success(service.search(caller, query).stream().map(SiteCertificateResponse::of).toList());
    }

    @Operation(summary = "站点的证书", description = "每个域名一条。一个域名签发失败,不影响其他域名。")
    @GetMapping("/api/v1/sites/{siteId}/certificates")
    Response<List<CertificateResponse>> list(@PathVariable long siteId) {
        return Response.success(service.list(siteId).stream().map(CertificateResponse::of).toList());
    }

    /**
     * 让失败的证书在后台立即重试。
     */
    @Operation(summary = "重试站点全部失败的证书", description = """
            在后台重新申请。距离上次尝试不到 15 分钟的域名会跳过,没有可以重试的域名时返回 409,规则与重试单个域名相同。""")
    @PostMapping("/api/v1/sites/{siteId}/certificates/retry")
    Response<List<CertificateResponse>> retry(@PathVariable long siteId) {
        return Response.success(service.retry(siteId).stream().map(CertificateResponse::of).toList());
    }

    @Operation(summary = "重试一个域名的证书", description = """
            在后台重新申请,不影响其他域名。出错时的 errorCode:
            - `RETRY_COOLDOWN`(409):距离这个域名上次尝试不到 15 分钟,details.retryAt 是可以重试的时间。
            - `NO_FAILED_CERTIFICATE`(409):证书没有失败,不用重试。
            - `DOMAIN_NOT_FOUND`(404):站点没有这个域名。

            等待域名解析的证书没有冷却时间,可以随时重试。""")
    @PostMapping("/api/v1/sites/{siteId}/certificates/{domain}/retry")
    Response<CertificateResponse> retryDomain(@PathVariable long siteId, @PathVariable String domain) {
        return Response.success(CertificateResponse.of(service.retry(siteId, domain)));
    }

    /**
     * 管理域名的证书。状态在 /system/status 里查看。
     */
    @Operation(summary = "重试管理域名的证书", description = "距离上次尝试要超过 15 分钟,否则返回 409。")
    @PostMapping("/api/v1/system/certificate/retry")
    Response<CertificateResponse> retryAdminDomain() {
        return Response.success(CertificateResponse.of(service.retryAdminDomain()));
    }
}
