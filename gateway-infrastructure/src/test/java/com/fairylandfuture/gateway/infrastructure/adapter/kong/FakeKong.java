package com.fairylandfuture.gateway.infrastructure.adapter.kong;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.springframework.util.DigestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模拟 Kong 管理接口的 /config 和 /status。
 */
public class FakeKong {

    /**
     * 拒绝配置时默认返回的内容。
     */
    public static final String REJECTION = """
            {"code":14,"name":"invalid declarative configuration","message":"declarative config is invalid"}""";
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpServer server;
    public volatile Mode mode = Mode.ACCEPT;
    public volatile String config = "";
    public volatile int loads;
    /**
     * 每次加载配置前等待的时间,模拟响应慢的 Kong。
     */
    public volatile Duration delay = Duration.ZERO;
    /**
     * 收到的加载请求数,包括还在处理的。
     */
    public final AtomicInteger requests = new AtomicInteger();
    /**
     * 不为 null 时,包含这段文字的配置一律拒绝,模拟 Kong 只拒绝某一张证书。
     */
    public volatile String rejectIfContains;
    /**
     * 拒绝配置时返回的内容。空字符串表示只有状态码,没有内容。
     */
    public volatile String rejection = REJECTION;
    /**
     * ERROR 和 ERROR_AFTER_LOADING 时返回的状态码和内容。
     */
    public volatile int errorStatus = 500;
    public volatile String errorBody = "{}";
    /**
     * /status 返回的状态码。
     */
    public volatile int statusCode = 200;
    /**
     * 不为 null 时,/status 返回这段内容,不再按 {@link #config} 计算。
     */
    public volatile String statusBody;
    /**
     * 最近一次加载请求的 Content-Type。
     */
    public volatile String contentType;

    FakeKong() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/config", this::load);
        server.createContext("/status", this::status);
        server.start();
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        if (bytes.length == 0) {
            exchange.sendResponseHeaders(status, -1);
        } else {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * 停止监听,之后的连接马上被拒绝,像 Kong 的容器停了。不能再启动。
     */
    void stop() {
        server.stop(0);
    }

    void reset() {
        mode = Mode.ACCEPT;
        loads = 0;
        config = "";
        delay = Duration.ZERO;
        requests.set(0);
        rejectIfContains = null;
        rejection = REJECTION;
        errorStatus = 500;
        errorBody = "{}";
        statusCode = 200;
        statusBody = null;
        contentType = null;
    }

    /**
     * 与 Kong 3.9.5 相同:配置里没有任何内容时返回 32 个 0,而不是 MD5。
     */
    private String hash() {
        if (config.lines().allMatch(line -> line.startsWith("_format_version:"))) {
            return "0".repeat(32);
        }
        return DigestUtils.md5DigestAsHex(config.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 与 Kong 相同,只接受 GET。
     */
    private void status(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("GET")) {
            reply(exchange, 405, "{\"message\":\"Method not allowed\"}");
            return;
        }
        String body = statusBody;
        reply(exchange, statusCode, body != null ? body : """
                {"server":{"total_requests":1},"configuration_hash":"%s"}""".formatted(hash()));
    }

    /**
     * 与 Kong 相同,只接受 POST。
     */
    private void load(HttpExchange exchange) throws IOException {
        if (!exchange.getRequestMethod().equals("POST")) {
            reply(exchange, 405, "{\"message\":\"Method not allowed\"}");
            return;
        }
        requests.incrementAndGet();
        contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("加载被中断");
        }
        String text = JSON.readTree(exchange.getRequestBody()).get("config").asString();
        String rejected = rejectIfContains;
        Mode current = rejected != null && text.contains(rejected) ? Mode.REJECT : mode;
        if (current == Mode.ACCEPT || current == Mode.ERROR_AFTER_LOADING) {
            config = text;
            loads++;
        }
        switch (current) {
            case ACCEPT -> reply(exchange, 201, "{}");
            case REJECT -> reply(exchange, 400, rejection);
            case ERROR, ERROR_AFTER_LOADING -> reply(exchange, errorStatus, errorBody);
        }
    }

    public enum Mode {ACCEPT, REJECT, ERROR, ERROR_AFTER_LOADING}
}
