package com.fairylandfuture.gateway.infrastructure.shared;

import com.fairylandfuture.gateway.infrastructure.config.GatewayProperties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCipherTest {

    private static SecretCipher cipher(String digit) {
        GatewayProperties properties = new GatewayProperties();
        properties.setMasterKey(digit.repeat(64));
        return new SecretCipher(properties);
    }

    @Test
    void roundTrip() {
        SecretCipher cipher = cipher("a");
        byte[] encrypted = cipher.encrypt("x", "私钥");
        assertThat(cipher.decrypt("x", encrypted)).isEqualTo("私钥");
        assertThat(cipher.encrypt("x", "私钥")).as("每次的随机数不同").isNotEqualTo(encrypted);
    }

    @Test
    void rejectsWrongKeyAndWrongOwner() {
        byte[] encrypted = cipher("a").encrypt("x", "secret");
        assertThatThrownBy(() -> cipher("b").decrypt("x", encrypted)).hasMessageContaining("GATEWAY_MASTER_KEY");
        assertThatThrownBy(() -> cipher("a").decrypt("y", encrypted)).isInstanceOf(IllegalStateException.class);
    }
}
