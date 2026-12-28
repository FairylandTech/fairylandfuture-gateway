package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.service.UpstreamApplicationService;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.upstream.UpstreamRequest;
import com.fairylandfuture.gateway.interfaces.rest.payload.upstream.UpstreamResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/upstreams")
@RequiredArgsConstructor
@Tag(name = "后端", description = "站点的 PROXY 规则把请求转发到这里")
class UpstreamController {

    private final UpstreamApplicationService service;

    @Operation(summary = "后端列表")
    @GetMapping
    Response<List<UpstreamResponse>> list() {
        return Response.success(service.list().stream().map(UpstreamResponse::of).toList());
    }

    @Operation(summary = "查看后端")
    @GetMapping("/{id}")
    Response<UpstreamResponse> get(@PathVariable long id) {
        return Response.success(UpstreamResponse.of(service.get(id)));
    }

    @Operation(summary = "登记后端", description = "不能登记本机回环、云主机元数据和网关内部的地址。")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Response<UpstreamResponse> create(@Valid @RequestBody UpstreamRequest request) {
        return Response.created(UpstreamResponse.of(service.create(request.getName(), request.getTargets())));
    }

    @Operation(summary = "修改后端", description = "立即在 Kong 生效。")
    @PutMapping("/{id}")
    Response<UpstreamResponse> update(@PathVariable long id, @Valid @RequestBody UpstreamRequest request) {
        return Response.success(UpstreamResponse.of(service.update(id, request.getName(), request.getTargets())));
    }

    @Operation(summary = "删除后端", description = "正在被站点使用时返回 409。")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable long id) {
        service.delete(id);
    }
}
