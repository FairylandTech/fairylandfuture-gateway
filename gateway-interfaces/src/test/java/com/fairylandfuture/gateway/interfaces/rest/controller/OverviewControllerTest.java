package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.overview.OverviewResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import static org.mockito.ArgumentMatchers.same;
import static org.mockito.BDDMockito.given;

class OverviewControllerTest extends ControllerTest {

    /**
     * 每个数量都不同,放错位置时能发现。
     */
    @Test
    void returnsEveryCount() {
        given(overview.overview(same(ADMIN))).willReturn(
                new OverviewResult(1, 2, 3, new OverviewResult.CertificateCounts(4, 5, 6, 7, 8, 9)));

        assertData(call(HttpMethod.GET, "/api/v1/overview", null), 200, """
                {"sites":1,"domains":2,"upstreams":3,"certificates":
                {"active":4,"pending":5,"failed":6,"expired":7,"renewalFailing":8,"waitingDns":9}}""");
    }
}
