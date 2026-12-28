package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;

import java.util.List;

/**
 * 每个站点保留最近的几个版本。正在使用的版本始终保留。
 */
public class RetentionPolicy {

    private final int keep;

    public RetentionPolicy(int keep) {
        this.keep = keep;
    }

    /**
     * 可以清理的版本。releases 是一个站点的全部版本,从新到旧排列。
     */
    public List<ReleaseDomain> findExpired(List<ReleaseDomain> releases) {
        return releases.stream().skip(keep).filter(release -> !release.isCurrent()).toList();
    }
}
