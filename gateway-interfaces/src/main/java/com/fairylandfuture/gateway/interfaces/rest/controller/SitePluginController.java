package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.service.PluginApplicationService;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.EffectivePluginsResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginConfigResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginPreviewResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginRequest;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 站点和规则上的插件设置。
 */
@RestController
@RequestMapping("/api/v1/sites/{siteId}")
@RequiredArgsConstructor
@Tag(name = "插件", description = "全局、站点和规则三层的插件设置。规则继承站点,站点继承全局,每个插件单独计算。"
        + "全局只作用于业务站点,不影响管理 API 和证书验证")
class SitePluginController {

    private final PluginApplicationService service;

    @Operation(summary = "站点的插件设置", description = "只有站点这一层的显式设置,继承的不列出。")
    @GetMapping("/plugins")
    Response<List<PluginConfigResponse>> listSite(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                                  @PathVariable long siteId) {
        return Response.success(service.list(caller, PluginLocation.site(siteId)).stream()
                .map(PluginConfigResponse::of).toList());
    }

    @Operation(summary = "设置站点的插件", description = """
            完整替换站点这一层的设置。OVERRIDE 替换全局的配置,DISABLED 关闭并且不再继承全局。
            站点的设置作用于全部适用的规则,规则可以再覆盖或禁用。与原来的设置相同时不重新下发。""")
    @PutMapping("/plugins/{name}")
    Response<PluginConfigResponse> putSite(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                           @PathVariable long siteId, @PathVariable String name,
                                           @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginConfigResponse.of(
                service.put(caller, PluginLocation.site(siteId), name, request.toCommand())));
    }

    @Operation(summary = "站点的插件恢复继承", description = "删除站点这一层的设置。没有设置时直接返回 204,不重新下发。")
    @DeleteMapping("/plugins/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSite(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable long siteId,
                    @PathVariable String name) {
        service.delete(caller, PluginLocation.site(siteId), name);
    }

    @Operation(summary = "预览站点的插件变化", description = "请求体与设置相同,另外可以传 {\"mode\":\"INHERIT\"} 模拟删除。不保存、不下发。")
    @PostMapping("/plugins/{name}/preview")
    Response<PluginPreviewResponse> previewSite(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                                @PathVariable long siteId, @PathVariable String name,
                                                @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginPreviewResponse.of(
                service.preview(caller, PluginLocation.site(siteId), name, request.toCommand())));
    }

    @Operation(summary = "规则的插件设置", description = "只有规则这一层的显式设置,继承的不列出。最终结果见 effective。")
    @GetMapping("/rules/{ruleId}/plugins")
    Response<List<PluginConfigResponse>> listRule(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                                  @PathVariable long siteId, @PathVariable long ruleId) {
        return Response.success(service.list(caller, PluginLocation.rule(siteId, ruleId)).stream()
                .map(PluginConfigResponse::of).toList());
    }

    @Operation(summary = "规则最终生效的插件", description = """
            按数据库里的设置计算的最终结果和来源,不代表 Kong 的实时状态,是否已同步见系统状态。
            普通用户看不到全局黑名单的地址,只看到条数。""")
    @GetMapping("/rules/{ruleId}/plugins/effective")
    Response<EffectivePluginsResponse> effective(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                                 @PathVariable long siteId, @PathVariable long ruleId) {
        return Response.success(EffectivePluginsResponse.of(service.effective(caller, siteId, ruleId)));
    }

    @Operation(summary = "设置规则的插件", description = """
            完整替换规则这一层的设置。插件必须适用于规则的类型,例如 key-auth 只用于 PROXY。
            与原来的设置相同时不重新下发。""")
    @PutMapping("/rules/{ruleId}/plugins/{name}")
    Response<PluginConfigResponse> putRule(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                           @PathVariable long siteId, @PathVariable long ruleId,
                                           @PathVariable String name, @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginConfigResponse.of(
                service.put(caller, PluginLocation.rule(siteId, ruleId), name, request.toCommand())));
    }

    @Operation(summary = "规则的插件恢复继承", description = "删除规则这一层的设置。没有设置时直接返回 204,不重新下发。")
    @DeleteMapping("/rules/{ruleId}/plugins/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteRule(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable long siteId,
                    @PathVariable long ruleId, @PathVariable String name) {
        service.delete(caller, PluginLocation.rule(siteId, ruleId), name);
    }

    @Operation(summary = "预览规则的插件变化", description = "请求体与设置相同,另外可以传 {\"mode\":\"INHERIT\"} 模拟删除。不保存、不下发。")
    @PostMapping("/rules/{ruleId}/plugins/{name}/preview")
    Response<PluginPreviewResponse> previewRule(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                                @PathVariable long siteId, @PathVariable long ruleId,
                                                @PathVariable String name, @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginPreviewResponse.of(
                service.preview(caller, PluginLocation.rule(siteId, ruleId), name, request.toCommand())));
    }
}
