package com.fairylandfuture.gateway.interfaces.web.error;

import com.fairylandfuture.gateway.common.trace.Trace;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.web.trace.TraceFilter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 过滤器里的异常(例如验证密钥时数据库不可用)不经过 ApiExceptionHandler,由 Tomcat 转到这里。
 */
@RestController
class ErrorResponseController implements ErrorController {

    @RequestMapping("/error")
    ResponseEntity<Response<Void>> error(HttpServletRequest request) {
        // 直接访问 /error 时没有状态码
        Integer code = (Integer) request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        HttpStatus status = code == null ? HttpStatus.NOT_FOUND : HttpStatus.valueOf(code);
        // TraceFilter 已经结束,恢复这次请求的 trace id
        try (var _ = Trace.start((String) request.getAttribute(TraceFilter.ATTRIBUTE))) {
            return ApiExceptionHandler.error(status, ApiExceptionHandler.codeOf(status),
                    status == HttpStatus.INTERNAL_SERVER_ERROR
                            ? ApiExceptionHandler.INTERNAL_ERROR : status.getReasonPhrase(), Map.of());
        }
    }
}
