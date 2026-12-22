package com.fairylandfuture.gateway.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 记录应用层在一段代码里输出的日志。这个模块的测试不启动 Spring,没有 OutputCaptureExtension,所以直接接在 Logback 上:
 * <pre>{@code
 * try (SiteServiceLogs logs = SiteServiceLogs.capture()) {
 *     gateway.createUpstream("web", "web:80");
 *     assertThat(logs.messages()).contains("后端 1 已创建,名称 web,地址 [web:80]");
 * }
 * }</pre>
 * 日志的格式(时间、trace id 的位置)由 gateway-bootstrap 的 application.yml 决定,这里只有内容和级别。
 */
final class SiteServiceLogs implements AutoCloseable {

    private static final String APPLICATION = "com.fairylandfuture.gateway.application";

    private final Logger logger = (Logger) LoggerFactory.getLogger(APPLICATION);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>() {
        @Override
        protected void append(ILoggingEvent event) {
            // trace id 要在输出日志的线程里当场取出,事后再读时那个线程可能已经清除了它
            event.prepareForDeferredProcessing();
            super.append(event);
        }
    };

    private SiteServiceLogs() {
        appender.start();
        logger.addAppender(appender);
    }

    /**
     * 从现在开始记录应用层全部的日志,关闭时停止。
     */
    static SiteServiceLogs capture() {
        return new SiteServiceLogs();
    }

    /**
     * 每条日志填好参数后的内容,按输出的顺序。
     */
    List<String> messages() {
        return events().stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    /**
     * 指定级别的日志。
     */
    List<String> messages(Level level) {
        return events().stream().filter(event -> event.getLevel() == level).map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    /**
     * 每条日志输出时所在线程的 trace id,没有时为 null。
     */
    List<String> traceIds() {
        return events().stream().map(event -> event.getMDCPropertyMap().get("traceId")).toList();
    }

    private List<ILoggingEvent> events() {
        return List.copyOf(appender.list);
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        appender.stop();
    }
}
