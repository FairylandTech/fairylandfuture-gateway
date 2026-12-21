package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.contract.shared.PluginLocation;
import com.fairylandfuture.gateway.application.service.PluginServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginConfigResponse;
import com.fairylandfuture.gateway.interfaces.rest.payload.plugin.PluginDefinitionResponse;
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
 * 插件目录和全局的插件设置。站点和规则上的设置见 SitePluginController。
 */
@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "插件", description = "全局、站点和规则三层的插件设置。规则继承站点,站点继承全局,每个插件单独计算。"
        + "全局只作用于业务站点,不影响管理 API 和证书验证")
class PluginController {

    private final PluginServiceApplication service;

    @Operation(summary = "插件列表", description = "当前用户可以使用的插件。scopes 只包括当前用户可以设置的层级。")
    @GetMapping("/plugins")
    Response<List<PluginDefinitionResponse>> catalog(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller) {
        return Response.success(service.catalog(caller).stream().map(PluginDefinitionResponse::of).toList());
    }

    @Operation(summary = "插件的表单定义", description = "配置的字段、类型、取值范围和默认值。默认值只用于填写表单,不会自动启用插件。")
    @GetMapping("/plugins/{name}/schema")
    Response<PluginDefinitionResponse> schema(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                              @PathVariable String name) {
        return Response.success(PluginDefinitionResponse.of(service.schema(caller, name)));
    }

    @Operation(summary = "全局的插件设置", description = "全局的默认值。没有设置的插件默认不启用。")
    @GetMapping("/global/plugins")
    Response<List<PluginConfigResponse>> list(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller) {
        return Response.success(service.list(caller, PluginLocation.global()).stream()
                .map(PluginConfigResponse::of).toList());
    }

    @Operation(summary = "设置全局的插件", description = """
            完整替换全局的设置,只能是 OVERRIDE。enforced 为 true 时直接使用这份配置,即使下级原来更严格;
            ip-restriction 只强制全局黑名单。提交前请先预览。与原来的设置相同时不重新下发。""")
    @PutMapping("/global/plugins/{name}")
    Response<PluginConfigResponse> put(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                       @PathVariable String name, @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginConfigResponse.of(
                service.put(caller, PluginLocation.global(), name, request.toCommand())));
    }

    @Operation(summary = "取消全局的插件", description = "删除全局的默认值。没有设置时直接返回 204,不重新下发。")
    @DeleteMapping("/global/plugins/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller, @PathVariable String name) {
        service.delete(caller, PluginLocation.global(), name);
    }

    @Operation(summary = "预览全局的插件变化", description = """
            请求体与设置相同,另外可以传 {"mode":"INHERIT"} 模拟删除。不保存、不下发。
            统计全部受影响的规则,特别是限制被放宽的。""")
    @PostMapping("/global/plugins/{name}/preview")
    Response<PluginPreviewResponse> preview(@RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
                                            @PathVariable String name, @Valid @RequestBody PluginRequest request) {
        return Response.success(PluginPreviewResponse.of(
                service.preview(caller, PluginLocation.global(), name, request.toCommand())));
    }
}
