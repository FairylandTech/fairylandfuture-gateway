package com.fairylandfuture.gateway;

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

    FakeKong() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/config", this::load);
        server.createContext("/status", exchange -> reply(exchange, 200, """
                {"server":{"total_requests":1},"configuration_hash":"%s"}""".formatted(hash())));
        server.start();
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void reset() {
        mode = Mode.ACCEPT;
        loads = 0;
        config = "";
        delay = Duration.ZERO;
        requests.set(0);
        rejectIfContains = null;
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

    private void load(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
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
            case REJECT -> reply(exchange, 400, """
                    {"code":14,"name":"invalid declarative configuration","message":"declarative config is invalid"}""");
            case ERROR, ERROR_AFTER_LOADING -> reply(exchange, 500, "{}");
        }
    }

    public enum Mode {ACCEPT, REJECT, ERROR, ERROR_AFTER_LOADING}
}
