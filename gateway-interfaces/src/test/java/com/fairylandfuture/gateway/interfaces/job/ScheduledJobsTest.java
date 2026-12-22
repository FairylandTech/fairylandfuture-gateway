package com.fairylandfuture.gateway.interfaces.job;

import com.fairylandfuture.gateway.application.publish.ConfigPublisher;
import com.fairylandfuture.gateway.application.service.CertificateApplicationService;
import com.fairylandfuture.gateway.application.service.CertificateIssuer;
import com.fairylandfuture.gateway.common.trace.Trace;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 定时任务没有请求,每一轮自己开始一个 trace id。
 */
class ScheduledJobsTest {

    private final ConfigPublisher publisher = mock(ConfigPublisher.class);
    private final CertificateIssuer issuer = mock(CertificateIssuer.class);
    private final CertificateApplicationService certificates = mock(CertificateApplicationService.class);
    private final ScheduledJobs jobs = new ScheduledJobs(publisher, issuer, certificates);

    @Test
    void eachRunHasItsOwnTraceId() {
        List<String> ids = new ArrayList<>();
        willAnswer(_ -> {
            ids.add(Trace.currentId());
            return null;
        }).given(publisher).reconcile();
        willAnswer(_ -> {
            ids.add(Trace.currentId());
            return null;
        }).given(certificates).purgeRetained();

        jobs.reconcile();
        jobs.reconcile();
        jobs.purgeRetainedCertificates();

        assertThat(ids).hasSize(3).doesNotHaveDuplicates().allSatisfy(id -> assertThat(id).matches("[0-9a-f]{32}"));
        assertThat(Trace.currentId()).as("结束后清除").isNull();
    }

    /**
     * 出错时要趁 trace id 还在时记下来,不交给调度器。
     */
    @Test
    void failedReconcileIsNotThrown() {
        willThrow(new IllegalStateException("Kong 未响应")).given(publisher).reconcile();

        assertThatCode(jobs::reconcile).doesNotThrowAnyException();
        assertThat(Trace.currentId()).isNull();
    }

    /**
     * 签发证书的 trace id 由应用层在后台线程里开始,这里只负责触发。
     */
    @Test
    void certificatesAreIssuedInTheBackground() {
        jobs.issueCertificates();

        verify(issuer).runInBackground();
    }
}
