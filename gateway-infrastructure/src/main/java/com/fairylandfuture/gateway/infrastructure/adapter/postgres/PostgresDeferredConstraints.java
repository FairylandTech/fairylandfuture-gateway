package com.fairylandfuture.gateway.infrastructure.adapter.postgres;

import com.fairylandfuture.gateway.domain.port.DeferredConstraints;
import com.fairylandfuture.gateway.infrastructure.persistence.mapper.ConstraintMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class PostgresDeferredConstraints implements DeferredConstraints {

    private final ConstraintMapper constraints;

    @Override
    public void check() {
        constraints.checkDeferred();
    }
}
