package com.fairylandfuture.gateway.domain.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetAddress;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DnsPolicyTest {

    @ParameterizedTest
    @CsvSource({
            "203.0.113.5,                  203.0.113.5,              true",
            "203.0.113.5 203.0.113.6,      203.0.113.6,              true",
            "203.0.113.5,                  203.0.113.5 198.51.100.9, false",
            "203.0.113.5,                  203.0.113.5 2001:db8::9,  true",
            "203.0.113.5,                  2001:db8::9,              false",
            "203.0.113.5 2001:db8::5,      203.0.113.5 2001:db8::9,  false",
            "203.0.113.5 2001:db8::5,      203.0.113.5 2001:db8:0:0::5, true"})
    void checksResolvedAddresses(String expected, String resolved, boolean ready) {
        List<InetAddress> addresses = Stream.of(resolved.split(" ")).map(InetAddress::ofLiteral).toList();
        assertThat(new DnsPolicy(List.of(expected.split(" "))).findProblem(addresses).isEmpty()).isEqualTo(ready);
    }

    @Test
    void isOptional() {
        assertThat(new DnsPolicy(null).isEnabled()).isFalse();
        assertThat(new DnsPolicy(List.of(" ")).isEnabled()).isFalse();
        assertThat(new DnsPolicy(List.of(" 203.0.113.5 ")).isEnabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"example.com", "203.0.113.0/24", "203.0.113"})
    void rejectsInvalidIp(String value) {
        assertThatThrownBy(() -> new DnsPolicy(List.of(value))).hasMessageContaining("GATEWAY_PUBLIC_IPS");
    }
}
