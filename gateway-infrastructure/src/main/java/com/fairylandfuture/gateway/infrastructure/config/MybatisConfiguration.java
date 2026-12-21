package com.fairylandfuture.gateway.infrastructure.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

@Configuration
@MapperScan("com.fairylandfuture.gateway.infrastructure.persistence.mapper")
class MybatisConfiguration {
}
