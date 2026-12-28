package com.fairylandfuture.gateway.domain.service;

import com.fairylandfuture.gateway.domain.model.release.ReleaseDomain;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RetentionPolicyTest {

    private final RetentionPolicy keepingThree = new RetentionPolicy(3);

    /**
     * 一个站点的版本 newest 到 1,从新到旧,current 是正在使用的版本。
     */
    private static List<ReleaseDomain> releases(int newest, int current) {
        return IntStream.iterate(newest, number -> number >= 1, number -> number - 1)
                .mapToObj(number -> ReleaseDomain.builder().siteId(1).number(number).current(number == current).build())
                .toList();
    }

    private List<Integer> expired(List<ReleaseDomain> releases) {
        return keepingThree.findExpired(releases).stream().map(ReleaseDomain::getNumber).toList();
    }

    @Test
    void keepsTheNewestReleases() {
        assertThat(expired(releases(5, 5))).containsExactly(2, 1);
        assertThat(expired(releases(4, 4))).containsExactly(1);
    }

    @Test
    void nothingExpiresWithinTheLimit() {
        assertThat(expired(releases(3, 3))).isEmpty();
        assertThat(expired(releases(1, 1))).isEmpty();
        assertThat(expired(List.of())).isEmpty();
    }

    /**
     * 回滚到很早的版本后,它排在保留的数量之外,仍然不能清理。
     */
    @Test
    void neverExpiresTheReleaseInUse() {
        assertThat(expired(releases(5, 1))).containsExactly(2);
        assertThat(expired(releases(5, 2))).containsExactly(1);
        assertThat(expired(releases(5, 4))).as("正在使用的版本在保留的范围内,不多占名额").containsExactly(2, 1);
    }
}
