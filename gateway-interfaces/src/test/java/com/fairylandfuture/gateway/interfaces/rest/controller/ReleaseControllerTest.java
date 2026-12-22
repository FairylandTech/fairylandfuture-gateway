package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.contract.result.release.PublishedRelease;
import com.fairylandfuture.gateway.application.contract.result.release.ReleaseResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

class ReleaseControllerTest extends ControllerTest {

    private static final String RELEASES = "/api/v1/sites/1/releases";
    private static final ReleaseResult RELEASE = new ReleaseResult(2, 4096, 3, "abc123", true, CREATED);
    private static final String RELEASE_JSON = """
            {"number":2,"size":4096,"fileCount":3,"sha256":"abc123","current":true,
            "createdAt":"2026-01-02T03:04:05Z"}""";

    /**
     * 请求体是 zip 本身,不是 multipart 也不是 JSON,应用层读到的字节要与发送的完全相同。
     */
    @ParameterizedTest
    @CsvSource({"true, 201", "false, 200"})
    void streamsTheBodyToTheService(boolean created, int status) throws IOException {
        byte[] zip = {'P', 'K', 3, 4, 0, -1, '\r', '\n', 127, -128};
        AtomicReference<byte[]> received = new AtomicReference<>();
        // 请求结束后流就不能读了,要在调用时读
        given(releases.publish(eq(1L), any())).willAnswer(invocation -> {
            received.set(invocation.<InputStream>getArgument(1).readAllBytes());
            return new PublishedRelease(RELEASE, created);
        });

        MvcTestResult result = request(ADMIN, HttpMethod.POST, RELEASES).contentType("application/zip").content(zip)
                .exchange();

        assertData(result, status, RELEASE_JSON);
        assertThat(received.get()).isEqualTo(zip);
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/json", "application/octet-stream", "multipart/form-data; boundary=x"})
    void acceptsOnlyZip(String contentType) {
        MvcTestResult result = request(ADMIN, HttpMethod.POST, RELEASES).contentType(contentType).content("{}")
                .exchange();

        assertThat(result).hasStatus(415).bodyJson().extractingPath("$.errorCode").isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        verifyNoInteractions(releases);
    }

    @Test
    void listsReleases() {
        given(releases.list(1)).willReturn(List.of(RELEASE,
                new ReleaseResult(1, 4, 1, "def456", false, CREATED)));

        assertData(call(HttpMethod.GET, RELEASES, null), 200, "[" + RELEASE_JSON + """
                ,{"number":1,"size":4,"fileCount":1,"sha256":"def456","current":false,
                "createdAt":"2026-01-02T03:04:05Z"}]""");
    }

    @Test
    void activatesARelease() {
        given(releases.activate(1, 2)).willReturn(RELEASE);

        assertData(call(HttpMethod.POST, RELEASES + "/2/activate", null), 200, RELEASE_JSON);
    }

    @Test
    void releaseNumberMustBeANumber() {
        assertBadRequest(HttpMethod.POST, RELEASES + "/latest/activate", null);
        verifyNoInteractions(releases);
    }
}
