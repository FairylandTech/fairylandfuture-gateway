package com.fairylandfuture.gateway.application.contract.result.system;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * reachable 为 false 时 inSync 一定为 false。
 */
@Getter
@AllArgsConstructor
public class ProxyStatus {

    private final boolean reachable;
    private final boolean inSync;
}
