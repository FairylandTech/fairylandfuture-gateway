package com.fairylandfuture.gateway.infrastructure.adapter.acme;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模拟 ACME 证书机构(RFC 8555 和 RFC 9773 中用到的部分)。
 * 会真正访问验证地址并核对应答,用测试 CA 签发证书。不检查请求的签名。
 */
public class FakeAcme {

    private static final JsonMapper JSON = new JsonMapper();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    /**
     * 这些域名的验证会失败。
     */
    public final Set<String> unreachable = ConcurrentHashMap.newKeySet();
    /**
     * 收到的 replaces 字段。
     */
    public final List<String> replaces = java.util.Collections.synchronizedList(new ArrayList<>());
    /**
     * 收到的请求,每个是路径的第一段,如 new-account、new-order。
     */
    public final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
    private final HttpServer server;
    private final KeyPair caKey;
    private final X509Certificate ca;
    private final AtomicInteger ids = new AtomicInteger();
    private final Map<String, String> accounts = new ConcurrentHashMap<>(); // 账号地址 → 公钥指纹
    private final Map<Integer, Order> orders = new ConcurrentHashMap<>();
    private final Map<Integer, String> authorizations = new ConcurrentHashMap<>(); // 订单 → 验证状态
    private final Map<Integer, String> failures = new ConcurrentHashMap<>();
    private final Map<Integer, String> chains = new ConcurrentHashMap<>();
    public volatile Visitor visitor;
    public volatile Instant renewalStart;
    public volatile Instant renewalEnd;
    public volatile boolean rateLimited;
    public volatile Duration retryAfter;
    public volatile boolean rejectReplaces;
    /**
     * 为 false 时目录里没有 renewalInfo,像不支持 RFC 9773 的证书机构。
     */
    public volatile boolean renewalInfoSupported;
    public volatile int issued;
    FakeAcme() throws IOException {
        try {
            caKey = keyPair();
            var name = new X500Name("CN=Fake ACME CA");
            var builder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE, new Date(),
                    Date.from(Instant.now().plus(Duration.ofDays(3650))), name, caKey.getPublic())
                    .addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
            ca = sign(builder);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::handle);
        server.start();
    }

    private static String token(Order order) {
        return "token_" + order.id + "-abcdefghijklmnop";
    }

    private static KeyPair keyPair() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(256);
        return generator.generateKeyPair();
    }

    private static JsonNode decode(String value) {
        return JSON.readTree(Base64.getUrlDecoder().decode(value));
    }

    private static void reply(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    String directory() {
        return url("/dir");
    }

    void reset() {
        forgetAccounts();
        unreachable.clear();
        replaces.clear();
        renewalStart = Instant.now().plus(Duration.ofDays(59));
        renewalEnd = Instant.now().plus(Duration.ofDays(61));
        rateLimited = false;
        retryAfter = Duration.ofDays(2);
        rejectReplaces = false;
        renewalInfoSupported = true;
        issued = 0;
        requests.clear();
    }

    public void forgetAccounts() {
        accounts.clear();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private void handle(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Replay-Nonce", UUID.randomUUID().toString().replace("-", ""));
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        String[] path = exchange.getRequestURI().getPath().split("/");
        try {
            requests.add(path[1]);
            switch (path[1]) {
                case "dir" -> {
                    Map<String, Object> directory = new LinkedHashMap<>(Map.of(
                            "newNonce", url("/nonce"), "newAccount", url("/new-account"), "newOrder", url("/new-order"),
                            "meta", Map.of("termsOfService", url("/terms"))));
                    if (renewalInfoSupported) {
                        directory.put("renewalInfo", url("/renewal"));
                    }
                    reply(exchange, 200, directory);
                }
                case "nonce" -> {
                    exchange.sendResponseHeaders(200, -1);
                    exchange.close();
                }
                case "renewal" -> reply(exchange, 200, Map.of("suggestedWindow",
                        Map.of("start", renewalStart.toString(), "end", renewalEnd.toString())));
                default -> {
                    JsonNode jws = JSON.readTree(exchange.getRequestBody());
                    JsonNode header = decode(jws.get("protected").asString());
                    String payload = jws.get("payload").asString();
                    JsonNode body = payload.isEmpty() ? null : decode(payload);
                    if (path[1].equals("new-account")) {
                        newAccount(exchange, header.get("jwk"), body);
                        return;
                    }
                    String account = header.get("kid").asString();
                    if (!accounts.containsKey(account)) {
                        throw new Problem(400, "accountDoesNotExist", "unknown account", Map.of());
                    }
                    if (path[1].equals("new-order")) {
                        newOrder(exchange, account, body);
                    } else {
                        existing(exchange, path[1], orders.get(Integer.parseInt(path[2])), body);
                    }
                }
            }
        } catch (Problem e) {
            e.headers.forEach(exchange.getResponseHeaders()::set);
            exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
            reply(exchange, e.status, Map.of(
                    "type", "urn:ietf:params:acme:error:" + e.type, "detail", e.getMessage()));
        } catch (Exception e) {
            e.printStackTrace();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        }
    }

    private void newAccount(HttpExchange exchange, JsonNode jwk, JsonNode body) throws Exception {
        if (!body.get("termsOfServiceAgreed").asBoolean()) {
            throw new Problem(403, "userActionRequired", "terms not agreed", Map.of());
        }
        String location = url("/account/" + ids.incrementAndGet());
        String canonical = "{\"crv\":\"%s\",\"kty\":\"%s\",\"x\":\"%s\",\"y\":\"%s\"}".formatted(
                jwk.get("crv").asString(), jwk.get("kty").asString(), jwk.get("x").asString(), jwk.get("y").asString());
        accounts.put(location, BASE64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8))));
        exchange.getResponseHeaders().set("Location", location);
        reply(exchange, 201, Map.of("status", "valid"));
    }

    private void newOrder(HttpExchange exchange, String account, JsonNode body) throws IOException {
        if (rateLimited) {
            throw new Problem(429, "rateLimited", "too many certificates", Map.of("Retry-After", String.valueOf(retryAfter.toSeconds())));
        }
        if (body.has("replaces")) {
            if (rejectReplaces) {
                throw new Problem(409, "alreadyReplaced", "already replaced", Map.of());
            }
            replaces.add(body.get("replaces").asString());
        }
        Order order = new Order(ids.incrementAndGet(), body.get("identifiers").get(0).get("value").asString(), account);
        orders.put(order.id, order);
        authorizations.put(order.id, "pending");
        exchange.getResponseHeaders().set("Location", url("/order/" + order.id));
        reply(exchange, 201, orderBody(order));
    }

    private void existing(HttpExchange exchange, String kind, Order order, JsonNode body) throws Exception {
        switch (kind) {
            case "order" -> reply(exchange, 200, orderBody(order));
            case "authz" -> reply(exchange, 200, Map.of(
                    "status", authorizations.get(order.id),
                    "identifier", Map.of("type", "dns", "value", order.domain),
                    "challenges", List.of(challengeBody(order))));
            case "challenge" -> {
                if (body != null && authorizations.get(order.id).equals("pending")) {
                    validate(order);
                }
                reply(exchange, 200, challengeBody(order));
            }
            case "finalize" -> {
                if (!authorizations.get(order.id).equals("valid")) {
                    throw new Problem(403, "orderNotReady", "order not ready", Map.of());
                }
                chains.put(order.id, issue(order, Base64.getUrlDecoder().decode(body.get("csr").asString())));
                issued++;
                reply(exchange, 200, orderBody(order));
            }
            case "certificate" -> {
                exchange.getResponseHeaders().set("Content-Type", "application/pem-certificate-chain");
                byte[] bytes = chains.get(order.id).getBytes(StandardCharsets.US_ASCII);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            }
            default -> throw new Problem(404, "malformed", "unknown path " + kind, Map.of());
        }
    }

    private void validate(Order order) throws Exception {
        String token = token(order);
        String expected = "200 " + token + "." + accounts.get(order.account);
        String actual = visitor.visit("/.well-known/acme-challenge/" + token);
        if (unreachable.contains(order.domain)) {
            failures.put(order.id, order.domain + ": Connection refused");
        } else if (!actual.equals(expected)) {
            failures.put(order.id, "expected <" + expected + "> but got <" + actual + ">");
        }
        authorizations.put(order.id, failures.containsKey(order.id) ? "invalid" : "valid");
    }

    private Map<String, Object> orderBody(Order order) {
        Map<String, Object> map = new LinkedHashMap<>();
        String authorization = authorizations.get(order.id);
        map.put("status", chains.containsKey(order.id) ? "valid" : authorization.equals("valid") ? "ready" : authorization);
        map.put("identifiers", List.of(Map.of("type", "dns", "value", order.domain)));
        map.put("authorizations", List.of(url("/authz/" + order.id)));
        map.put("finalize", url("/finalize/" + order.id));
        if (chains.containsKey(order.id)) {
            map.put("certificate", url("/certificate/" + order.id));
        }
        return map;
    }

    private Map<String, Object> challengeBody(Order order) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "http-01");
        map.put("url", url("/challenge/" + order.id));
        map.put("token", token(order));
        map.put("status", authorizations.get(order.id));
        if (failures.containsKey(order.id)) {
            map.put("error", Map.of("type", "urn:ietf:params:acme:error:connection", "detail", failures.get(order.id)));
        }
        return map;
    }

    private String issue(Order order, byte[] encodedCsr) throws Exception {
        var csr = new JcaPKCS10CertificationRequest(encodedCsr);
        Instant now = Instant.now();
        var utils = new JcaX509ExtensionUtils();
        var builder = new JcaX509v3CertificateBuilder(ca, BigInteger.valueOf(1000 + order.id), Date.from(now),
                Date.from(now.plus(Duration.ofDays(90))), new X500Name("CN=" + order.domain), csr.getPublicKey())
                .addExtension(Extension.subjectAlternativeName, false,
                        new GeneralNames(new GeneralName(GeneralName.dNSName, order.domain)))
                .addExtension(Extension.authorityKeyIdentifier, false, utils.createAuthorityKeyIdentifier(ca));
        var text = new StringWriter();
        try (var writer = new JcaPEMWriter(text)) {
            writer.writeObject(sign(builder));
            writer.writeObject(ca);
        }
        return text.toString();
    }

    private X509Certificate sign(org.bouncycastle.cert.X509v3CertificateBuilder builder) throws Exception {
        var signer = new JcaContentSignerBuilder("SHA256withECDSA").build(caKey.getPrivate());
        return new JcaX509CertificateConverter().getCertificate(builder.build(signer));
    }

    /**
     * 按路径访问被验证的网站,返回“状态码 内容”。
     */
    public interface Visitor {
        String visit(String path) throws Exception;
    }

    private static class Order {
        final int id;
        final String domain;
        final String account;

        Order(int id, String domain, String account) {
            this.id = id;
            this.domain = domain;
            this.account = account;
        }
    }

    private static class Problem extends RuntimeException {
        final int status;
        final String type;
        final Map<String, String> headers;

        Problem(int status, String type, String detail, Map<String, String> headers) {
            super(detail);
            this.status = status;
            this.type = type;
            this.headers = headers;
        }
    }
}
