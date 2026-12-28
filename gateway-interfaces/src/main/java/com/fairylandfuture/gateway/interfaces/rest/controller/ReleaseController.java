package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.release.PublishedRelease;
import com.fairylandfuture.gateway.application.service.ReleaseApplicationService;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.release.ReleaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

@RestController
@RequestMapping("/api/v1/sites/{siteId}/releases")
@RequiredArgsConstructor
@Tag(name = "发布版本", description = "STATIC 规则使用的静态文件")
class ReleaseController {

    private final ReleaseApplicationService service;

    @Operation(summary = "版本列表")
    @GetMapping
    Response<List<ReleaseResponse>> list(@PathVariable long siteId) {
        return Response.success(service.list(siteId).stream().map(ReleaseResponse::of).toList());
    }

    /**
     * 请求体就是 zip 文件本身,边接收边写入磁盘。
     */
    @RequestBody(required = true, content = @Content(
            mediaType = "application/zip", schema = @Schema(type = "string", format = "binary")))
    @Operation(summary = "上传 zip 并发布", description = """
            请求体是 zip 文件本身,index.html 要在 zip 的根目录。完整解压并检查后才切换,立即生效;失败时继续使用旧版本。

            内容(SHA-256)与正在使用的版本相同时,不新建版本,返回 200 和当前版本;否则返回 201。所以可以安全重试。

            默认上限(部署时可以调整):zip 200 MB,解压后 1 GB,20000 个文件。超过时 errorCode 为 PACKAGE_TOO_LARGE。
            默认保留最近 5 个版本,自动清理更早的,正在使用的版本始终保留。""")
    @ApiResponse(responseCode = "201", description = "已发布新版本", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "内容与正在使用的版本相同,没有新建版本", useReturnTypeSchema = true)
    @PostMapping(consumes = "application/zip")
    Response<ReleaseResponse> publish(@PathVariable long siteId, InputStream body,
                                      @Parameter(hidden = true) HttpServletResponse response) throws IOException {
        PublishedRelease published = service.publish(siteId, body);
        ReleaseResponse release = ReleaseResponse.of(published.getRelease());
        if (!published.isCreated()) {
            return Response.success(release);
        }
        response.setStatus(HttpServletResponse.SC_CREATED);
        return Response.created(release);
    }

    @Operation(summary = "切换到指定版本", description = "用于回滚,立即生效。")
    @PostMapping("/{number}/activate")
    Response<ReleaseResponse> activate(@PathVariable long siteId, @PathVariable int number) {
        return Response.success(ReleaseResponse.of(service.activate(siteId, number)));
    }
}
