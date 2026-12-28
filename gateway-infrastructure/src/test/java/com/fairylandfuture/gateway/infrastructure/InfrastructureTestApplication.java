package com.fairylandfuture.gateway.infrastructure;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * 只有基础设施层的应用:扫描这个包,里面没有 application 和 interfaces 的类。由 {@link InfrastructureTest} 启动。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
class InfrastructureTestApplication {
}
