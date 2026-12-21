package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.shared.CurrentUser;
import com.fairylandfuture.gateway.application.service.SearchServiceApplication;
import com.fairylandfuture.gateway.interfaces.rest.payload.Response;
import com.fairylandfuture.gateway.interfaces.rest.payload.search.SearchResponse;
import com.fairylandfuture.gateway.interfaces.web.shared.CallerAttribute;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 普通用户也可以访问,只搜索他自己的站点。按所有者过滤在应用层完成。
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "搜索", description = "按关键字同时搜索站点、后端和用户")
class SearchController {

    private final SearchServiceApplication service;

    @Operation(summary = "全局搜索", description = """
            不区分大小写,按包含匹配,关键字里的 % 和 _ 按字面匹配。国际化域名按 punycode 匹配。
            管理员搜索全部站点和用户;普通用户只搜索自己的站点,users 为 null。后端所有用户都能搜索。
            每个类别最多返回 limit 个,hasMore 为 true 时还有更多,没有总数。
            没有传 q 时返回 400;q 去掉首尾空格后为空,或超过 253 个字符时返回 422。""")
    @GetMapping("/api/v1/search")
    Response<SearchResponse> search(
            @RequestAttribute(CallerAttribute.NAME) CurrentUser caller,
            @Parameter(description = "关键字,去掉首尾空格后 1 到 253 个字符")
            @RequestParam String q,
            @Parameter(description = "每个类别最多返回的数量,1 到 20。超出时取最接近的值")
            @RequestParam(defaultValue = "5") int limit) {
        return Response.success(SearchResponse.of(service.search(caller, q, limit)));
    }
}
