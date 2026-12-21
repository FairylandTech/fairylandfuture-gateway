package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.SiteServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.SiteRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.site.SiteResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/sites")
@RequiredArgsConstructor
@Tag(name = "站点", description = "绑定域名和转发规则。普通用户只能管理自己的站点")
class SiteController {

    private final SiteServiceApplication service;

    @Operation(summary = "站点列表", description = """
            管理员看到全部站点,普通用户只看到自己的。
            创建站点后没有收到响应时,可以用 externalRef 查询是否已经创建。""")
    @GetMapping
    Response<List<SiteResponse>> list(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                      @Parameter(description = "只返回有这个外部标识的站点,没有时返回空数组")
                                      @RequestParam(required = false) String externalRef) {
        return Response.success(service.list(caller, externalRef).stream().map(SiteResponse::of).toList());
    }

    @Operation(summary = "查看站点")
    @GetMapping("/{siteId}")
    Response<SiteResponse> get(@PathVariable long siteId) {
        return Response.success(SiteResponse.of(service.get(siteId)));
    }

    @Operation(summary = "新建站点", description = "保存后立即在 Kong 生效。后端要先登记。")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Response<SiteResponse> create(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                  @Valid @RequestBody SiteRequest request) {
        return Response.created(SiteResponse.of(service.create(caller, request.toCommand())));
    }

    @Operation(summary = "修改站点", description = """
            要提交全部内容,没有传的黑白名单、限流和鉴权设置会被取消,没有列出的域名会被移除。
            只增加或移除域名时,使用“站点域名”的接口,避免并发修改互相覆盖。""")
    @PutMapping("/{siteId}")
    Response<SiteResponse> update(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable long siteId,
                                  @Valid @RequestBody SiteRequest request) {
        return Response.success(SiteResponse.of(service.update(caller, siteId, request.toCommand())));
    }

    @Operation(summary = "删除站点", description = "域名立即停止访问,访问密钥和已发布的文件一起删除,不能恢复。有效的证书默认保留 7 天,期间同一用户重新绑定域名时直接使用。")
    @DeleteMapping("/{siteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long siteId) {
        service.delete(siteId);
    }
}
