package com.fairylandfuture.gateway.domain.model.site.valueobject;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminHostConfigTest {

    private static AdminHost create(String domain, String... allow) {
        return new AdminHost(domain, List.of(allow));
    }

    @Test
    void isOptional() {
        assertThat(create("").getName()).isEmpty();
        assertThat(create(null).getName()).isEmpty();
        assertThat(create("Admin.Example.com").getName()).contains(DomainName.parse("admin.example.com"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "10.0.0.0/8", "0.0.0.0/0", "2001:db8::1", "2001:db8::/32", "::/0"})
    void acceptsIpAndCidr(String value) {
        assertThat(create("a.com", value).getAllow()).containsExactly(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0", "10.0.0.0/33", "10.0.0.256", "example.com", "10.0.0.0/", "10.0.0.0/8/8", "/8",
            "2001:db8::/129", "10.0.0.0/-1", "fe80::1%eth0/64"})
    void rejectsInvalidAllow(String value) {
        assertThatThrownBy(() -> create("a.com", value)).hasMessageContaining("GATEWAY_ADMIN_ALLOW");
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "https://a.com", "a.com:443", "*.a.com", "1.2.3.4"})
    void rejectsInvalidDomain(String value) {
        assertThatThrownBy(() -> create(value)).hasMessageContaining("GATEWAY_ADMIN_DOMAIN");
    }

    private static AdminHost web(String domain, String url) {
        return new AdminHost(domain, List.of(), url);
    }

    @ParameterizedTest
    @CsvSource({"http://admin-web:8080, http://admin-web:8080", "http://admin-web:8080/, http://admin-web:8080",
            "' HTTP://Admin-Web ', http://admin-web", "http://10.0.0.5:80, http://10.0.0.5:80",
            "http://web_1.example.com:65535, http://web_1.example.com:65535"})
    void acceptsWebUrl(String value, String expected) {
        assertThat(web("a.com", value).getWebUrl()).contains(expected);
    }

    @Test
    void webUrlIsOptional() {
        assertThat(create("a.com").getWebUrl()).isEmpty();
        assertThat(web("a.com", null).getWebUrl()).isEmpty();
        assertThat(web("a.com", " ").getWebUrl()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin-web:8080", "https://admin-web", "ftp://admin-web", "//admin-web", "http://", "http:///",
            "http://a:secret@admin-web", "http://secret@admin-web", "http://admin-web/ui", "http://admin-web//",
            "http://admin-web?a=1", "http://admin-web/?", "http://admin-web#a", "http://admin-web:", "http://admin-web:0",
            "http://admin-web:65536", "http://admin-web:abc", "http://a..b", "http://-a", "http://a-.b", "http://a b",
            "http://1.2.3", "http://1.2.3.256", "http://[::1]:8080", "http://admin-web:8080\nx", "http://管理"})
    void rejectsInvalidWebUrl(String value) {
        assertThatThrownBy(() -> web("a.com", value)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("GATEWAY_WEB_URL").message().doesNotContain("secret");
        assertThatThrownBy(() -> web(null, value)).as("没有管理域名时也检查").hasMessageContaining("GATEWAY_WEB_URL");
    }
}
