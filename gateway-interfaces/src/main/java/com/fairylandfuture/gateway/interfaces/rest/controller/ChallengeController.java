package com.fairylandfuture.gateway.interfaces.rest.controller;

import com.fairylandfuture.gateway.application.service.CertificateServiceApplication;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 应答证书机构的域名验证。由 Kong 从公网转发过来,不需要密钥。
 */
@RestController
@RequiredArgsConstructor
class ChallengeController {

    private final CertificateServiceApplication service;

    @GetMapping("/.well-known/acme-challenge/{token}")
    ResponseEntity<String> answer(@PathVariable String token) {
        return service.answerChallenge(token)
                .map(body -> ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(body))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
