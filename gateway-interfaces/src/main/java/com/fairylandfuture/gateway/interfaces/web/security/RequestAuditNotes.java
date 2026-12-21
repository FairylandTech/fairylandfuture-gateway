package com.fairylandfuture.gateway.interfaces.web.security;

import com.fairylandfuture.gateway.application.port.AuditNotes;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 把说明保存在当前请求里,由 ApiKeyFilter 写入操作日志。后台任务没有请求,会忽略。
 */
@Component
class RequestAuditNotes implements AuditNotes {

    static final String ATTRIBUTE = "audit.detail";

    @Override
    public void note(String detail) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request != null) {
            request.setAttribute(ATTRIBUTE, detail, RequestAttributes.SCOPE_REQUEST);
        }
    }
}
