package com.fairylandfuture.gateway.infrastructure.adapter.acme;

import com.fairylandfuture.gateway.common.exception.CertificateAuthorityException;
import com.fairylandfuture.gateway.common.support.Pem;
import com.fairylandfuture.gateway.domain.model.certificate.AcmeAccountDomain;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.IssuedCertificate;
import com.fairylandfuture.gateway.domain.model.certificate.valueobject.RenewalWindow;
import com.fairylandfuture.gateway.domain.port.CertificateAuthority;
import com.fairylandfuture.gateway.domain.repository.AcmeAccountRepository;
import com.fairylandfuture.gateway.domain.repository.ChallengeRepository;
import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.shredzone.acme4j.*;
import org.shredzone.acme4j.challenge.Http01Challenge;
import org.shredzone.acme4j.exception.AcmeException;
import org.shredzone.acme4j.exception.AcmeNotSupportedException;
import org.shredzone.acme4j.exception.AcmeRateLimitedException;
import org.shredzone.acme4j.exception.AcmeServerException;
import org.shredzone.acme4j.util.KeyPairUtils;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URI;
import java.security.KeyPair;
import java.security.Security;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * 与证书机构交互:注册账号、验证域名、签发证书。
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AcmeCertificateAuthority implements CertificateAuthority {

    private static final Duration TIMEOUT = Duration.ofMinutes(2);
    private static final String CURVE = "secp256r1";

    static {
        Security.addProvider(new BouncyCastleProvider()); // acme4j 生成密钥时需要
    }

    private final GatewayProperties properties;
    private final AcmeAccountRepository accounts;
    private final ChallengeRepository challenges;
    private final Session session;

    private static Order createOrder(Login login, String domain, X509Certificate replaced) throws AcmeException {
        if (replaced != null) {
            try {
                // 说明这是续期,Let's Encrypt 对此放宽频率限制
                return login.newOrder().domain(domain).replaces(replaced).create();
            } catch (AcmeNotSupportedException e) {
                log.debug("证书机构不支持续期订单,按普通订单申请 {}", domain);
            } catch (AcmeServerException e) {
                if (e instanceof AcmeRateLimitedException || isType(e, "accountDoesNotExist")) {
                    throw e;
                }
                // 例如旧证书已经被替换过(上次签发成功但没保存),按普通订单申请
                log.warn("证书机构没有接受 {} 的续期订单,按普通订单申请:{}", domain, e.getMessage());
            }
        }
        return login.newOrder().domain(domain).create();
    }

    private static CertificateAuthorityException translate(AcmeException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        Instant retryAfter = e instanceof AcmeRateLimitedException limited ? limited.getRetryAfter().orElse(null) : null;
        return new CertificateAuthorityException(message, retryAfter, e);
    }

    private static boolean isType(AcmeServerException e, String type) {
        return e.getType().toString().endsWith(":" + type);
    }

    private static String describe(Problem problem) {
        return problem.getDetail().orElseGet(() -> problem.getType().toString());
    }

    @Override
    public String directory() {
        return properties.getAcme().getDirectory().toString();
    }

    @Override
    public boolean termsAgreed() {
        return properties.getAcme().isTermsAgreed();
    }

    @Override
    public IssuedCertificate issue(String domain, X509Certificate replaced) throws InterruptedException {
        try {
            return issueWithAccount(domain, replaced);
        } catch (AcmeException e) {
            throw translate(e);
        }
    }

    @Override
    public Optional<RenewalWindow> suggestRenewal(X509Certificate certificate) {
        try {
            RenewalInfo info = login().bindRenewalInfo(certificate);
            info.fetch();
            return Optional.of(new RenewalWindow(info.getSuggestedWindowStart(), info.getSuggestedWindowEnd()));
        } catch (AcmeNotSupportedException e) {
            return Optional.empty();
        } catch (AcmeException e) {
            throw translate(e);
        }
    }

    private IssuedCertificate issueWithAccount(String domain, X509Certificate replaced)
            throws AcmeException, InterruptedException {
        try {
            return issue(login(), domain, replaced);
        } catch (AcmeServerException e) {
            if (!isType(e, "accountDoesNotExist")) {
                throw e;
            }
            // 证书机构已删除账号(测试环境会定期清理),重新注册
            log.warn("证书机构已删除 ACME 账号,重新注册");
            accounts.remove(directory());
            return issue(login(), domain, replaced);
        }
    }

    private IssuedCertificate issue(Login login, String domain, X509Certificate replaced)
            throws AcmeException, InterruptedException {
        Order order = createOrder(login, domain, replaced);
        for (Authorization authorization : order.getAuthorizations()) {
            authorize(authorization);
        }
        order.waitUntilReady(TIMEOUT);
        KeyPair keyPair = KeyPairUtils.createECKeyPair(CURVE);
        order.execute(keyPair);
        if (order.waitForCompletion(TIMEOUT) != Status.VALID) {
            throw new AcmeException(order.getError().map(AcmeCertificateAuthority::describe).orElse("证书机构没有说明原因"));
        }
        StringWriter chain = new StringWriter();
        try {
            order.getCertificate().writeCertificate(chain);
        } catch (IOException e) {
            throw new AcmeException("读取证书失败", e);
        }
        return new IssuedCertificate(domain, chain.toString(), Pem.encode(keyPair.getPrivate()));
    }

    private void authorize(Authorization authorization) throws AcmeException, InterruptedException {
        if (authorization.getStatus() == Status.VALID) {
            return;
        }
        Http01Challenge challenge = authorization.findChallenge(Http01Challenge.class)
                .orElseThrow(() -> new AcmeException("证书机构没有提供 HTTP 验证方式"));
        challenges.save(challenge.getToken(), challenge.getAuthorization());
        try {
            challenge.trigger();
            if (challenge.waitForCompletion(TIMEOUT) != Status.VALID) {
                throw new AcmeException("域名验证失败:"
                        + challenge.getError().map(AcmeCertificateAuthority::describe).orElse("证书机构没有说明原因"));
            }
            log.info("{} 的域名验证已通过", authorization.getIdentifier().getDomain());
        } finally {
            challenges.remove(challenge.getToken());
        }
    }

    private Login login() throws AcmeException {
        Optional<AcmeAccountDomain> stored = accounts.find(directory());
        try {
            if (stored.isPresent()) {
                KeyPair keyPair = KeyPairUtils.readKeyPair(new StringReader(stored.get().getPrivateKey()));
                return session.login(URI.create(stored.get().getAccountUrl()).toURL(), keyPair);
            }
            KeyPair keyPair = KeyPairUtils.createECKeyPair(CURVE);
            AccountBuilder builder = new AccountBuilder().agreeToTermsOfService().useKeyPair(keyPair);
            String email = properties.getAcme().getEmail();
            if (StringUtils.hasText(email)) {
                builder.addEmail(email);
            }
            Login login = builder.createLogin(session);
            StringWriter privateKey = new StringWriter();
            KeyPairUtils.writeKeyPair(keyPair, privateKey);
            accounts.add(AcmeAccountDomain.create(directory(),
                    login.getAccount().getLocation().toString(), privateKey.toString()));
            log.info("已在证书机构注册 ACME 账号:{}", login.getAccount().getLocation());
            return login;
        } catch (IOException e) {
            throw new AcmeException("ACME 账号无法读取", e);
        }
    }
}
