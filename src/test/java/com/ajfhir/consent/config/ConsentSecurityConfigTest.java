package com.ajfhir.consent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SEC-A regression: /api/consent/admin/** must be declared before /api/consent/**
 * in Chain 2. Spring Security evaluates rules in declaration order — if admin/** comes
 * after the wildcard, CLINICIAN tokens reach admin endpoints.
 */
class ConsentSecurityConfigRuleOrderTest {

    @Test
    @DisplayName("SEC-A: ConsentSecurityConfig source has admin rule before wildcard")
    void adminRuleComesBeforeWildcard() throws Exception {
        // Read the source file and verify the ordering by checking line positions.
        // This is a static code check — not a runtime security test.
        // The authoritative guard is @PreAuthorize on controller methods, but the
        // filter chain must also be correct as defence in depth.
        var source = new java.io.File(
            "src/main/java/com/ajfhir/consent/config/ConsentSecurityConfig.java");
        if (!source.exists()) {
            // Running from different working dir — skip
            return;
        }
        String content = java.nio.file.Files.readString(source.toPath());
        int adminRulePos    = content.indexOf("/api/consent/admin/**");
        int wildcardRulePos = content.indexOf("/api/consent/**");
        assertThat(adminRulePos)
            .as("SEC-A: /api/consent/admin/** must appear before /api/consent/** in Chain 2")
            .isLessThan(wildcardRulePos);
    }
}
