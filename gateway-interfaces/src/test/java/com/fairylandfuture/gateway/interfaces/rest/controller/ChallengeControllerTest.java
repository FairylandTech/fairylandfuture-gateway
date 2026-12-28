package com.fairylandfuture.gateway.interfaces.rest.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/**
 * 证书机构按 ACME 的约定读取纯文本,不能套统一的返回格式。
 */
class ChallengeControllerTest extends ControllerTest {

    @Test
    void answersWithPlainTextWithoutAKey() {
        given(certificates.answerChallenge("tok_en-1")).willReturn(Optional.of("tok_en-1.thumbprint"));

        assertThat(mvc.get().uri("/.well-known/acme-challenge/tok_en-1")).hasStatusOk()
                .hasContentTypeCompatibleWith(MediaType.TEXT_PLAIN).bodyText().isEqualTo("tok_en-1.thumbprint");
    }

    @Test
    void unknownTokensAreNotFound() {
        given(certificates.answerChallenge("missing")).willReturn(Optional.empty());

        assertThat(mvc.get().uri("/.well-known/acme-challenge/missing")).hasStatus(404).bodyText().isEmpty();
    }
}
