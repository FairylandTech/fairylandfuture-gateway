package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.service.AuditApplicationService;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.audit.AuditLogResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 只有管理员可以访问,由 AccessInterceptor 保证。
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "系统")
class AuditLogController {

    private final AuditApplicationService service;

    /**
     * 新的在前。翻页时把上一页最后一条的 id 传给 before。
     */
    @Operation(summary = "操作日志", description = "新的在前。记录所有修改操作,包括被拒绝的。")
    @GetMapping("/api/v1/audit-logs")
    Response<List<AuditLogResponse>> list(@Parameter(description = "只返回编号小于它的记录。翻页时填写上一页最后一条的 id,不传时从最新的开始",
                                                  schema = @Schema(type = "integer", format = "int64"))
                                          @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
                                          @Parameter(description = "返回的条数,最多 500")
                                          @RequestParam(defaultValue = "100") int limit) {
        return Response.success(service.findBefore(before, limit).stream().map(AuditLogResponse::of).toList());
    }
}
