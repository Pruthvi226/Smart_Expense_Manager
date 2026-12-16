package com.smartexpensemanager.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TotpServiceTest {
    private final TotpService service = new TotpService();

    @Test
    void generatesAProvisioningSecretAndUri() {
        String secret = service.generateSecret();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(service.provisioningUri("user@example.com", secret))
                .startsWith("otpauth://totp/SmartExpense:user@example.com?");
    }

    @Test
    void rejectsMalformedAndUnknownCodes() {
        String secret = service.generateSecret();
        assertThat(service.verify(secret, null)).isFalse();
        assertThat(service.verify(secret, "abcdef")).isFalse();
    }
}
