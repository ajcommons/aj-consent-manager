/*
 * AJ FHIR Consent Manager — Community Edition
 * Copyright 2026 AKHester Technologies (ajfhir.org)
 * Copyright 2026 AJCommons.org
 *
 * This file is part of the AJ FHIR Consent Manager.
 *
 * The AJ FHIR Consent Manager is free software: you can redistribute it
 * and/or modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation, either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * For commercial licensing (proprietary modifications, Enterprise Edition,
 * HIPAA BAA): https://akhester.com or enterprise@ajfhir.org
 */
package com.ajfhir.consent.config;

import ca.uhn.fhir.context.FhirContext;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executor;

/**
 * Spring configuration for the Consent Manager.
 *
 * <p>Portability changes:
 * <ul>
 *   <li>Key source configuration now reads from {@link ConsentManagerProperties}
 *       instead of {@code @Value} fields — supports jwks-uri, JWK string, or file.
 *   <li>{@link #validateConfiguration()} reports which key mode is active and
 *       whether the platform auth server bridge is enabled.
 * </ul>
 */
@Configuration
@EnableAsync
public class ConsentManagerConfig {

    private static final Logger log = LoggerFactory.getLogger(ConsentManagerConfig.class);

    private final Environment              env;
    private final ConsentManagerProperties props;

    public ConsentManagerConfig(Environment env, ConsentManagerProperties props) {
        this.env   = env;
        this.props = props;
    }

    // ── HAPI FHIR context ─────────────────────────────────────────────────

    @Bean
    public FhirContext fhirContext() {
        FhirContext ctx = FhirContext.forR4();
        ctx.getRestfulClientFactory().setConnectTimeout(10_000);
        ctx.getRestfulClientFactory().setSocketTimeout(30_000);
        return ctx;
    }

    // ── RSA public key bean (optional fallback) ────────────────────────────
    //
    // TokenClaimsExtractor handles key loading itself using ConsentManagerProperties
    // (supports jwks-uri, JWK string, file, or this bean as last resort).
    // This bean is only used when none of the three property-based sources are
    // configured — it generates an ephemeral key for development/test convenience.
    // In production, set consent-manager.jwks-uri instead.

    @Bean
    @ConditionalOnMissingBean(RSAKey.class)
    public RSAKey rsaPublicKey() throws Exception {
        String jwkJson = props.getRsaPublicKeyJwk();
        if (jwkJson != null && !jwkJson.isBlank()) {
            log.info("rsaPublicKey bean: loading from rsa-public-key-jwk property");
            return RSAKey.parse(jwkJson);
        }

        String jwkPath = props.getRsaPublicKeyPath();
        if (jwkPath != null && !jwkPath.isBlank()) {
            log.info("rsaPublicKey bean: loading from file: {}", jwkPath);
            return RSAKey.parse(Files.readString(Path.of(jwkPath)));
        }

        // Ephemeral key — only used when jwks-uri is also absent.
        // TokenClaimsExtractor will log a warning and use ImmutableJWKSet.
        log.warn("rsaPublicKey bean: generating ephemeral key — " +
                 "token validation will reject tokens from a real auth server. " +
                 "Set consent-manager.jwks-uri for production.");
        return new RSAKeyGenerator(2048)
                .keyID("consent-manager-dev-" + System.currentTimeMillis())
                .generate();
    }

    // ── Startup validation ────────────────────────────────────────────────

    @EventListener(ApplicationReadyEvent.class)
    public void validateConfiguration() {
        // MINOR-2 FIX: also skip validation in integration test profiles.
        // @SpringBootTest may use "test", "integration", or "it" profiles.
        // Previously only "test" was checked — integration tests that used a
        // different profile would hit IllegalStateException on startup because
        // AUTH_SERVER_JWKS_URI is not set in the test environment.
        var profiles = java.util.Arrays.asList(env.getActiveProfiles());
        boolean isTest = profiles.stream().anyMatch(p ->
            p.equals("test") || p.equals("integration") || p.equals("it") || p.startsWith("test-"));
        if (isTest) {
            log.info("ConsentManagerConfig: skipping production validation in profile: {}", profiles);
            return;
        }

        boolean hasJwksUri = props.getJwksUri()          != null && !props.getJwksUri().isBlank();
        boolean hasJwkStr  = props.getRsaPublicKeyJwk()  != null && !props.getRsaPublicKeyJwk().isBlank();
        boolean hasJwkPath = props.getRsaPublicKeyPath()  != null && !props.getRsaPublicKeyPath().isBlank();

        if (!hasJwksUri && !hasJwkStr && !hasJwkPath) {
            throw new IllegalStateException(
                "SECURITY: No JWT key source configured. Set one of:\n" +
                "  consent-manager.jwks-uri            (recommended — handles key rotation)\n" +
                "  consent-manager.rsa-public-key-jwk  (static JWK JSON string)\n" +
                "  consent-manager.rsa-public-key-path (path to JWK file)\n" +
                "Epic:        set jwks-uri=https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks\n" +
                "Platform:    export from GET http://<your-auth-server>/oauth2/jwks");
        }

        if (hasJwksUri) {
            // SEC-3 FIX: reject HTTP JWKS URIs in production — an http:// JWKS endpoint
            // allows MITM interception of signing keys, enabling token forgery.
            String jwksUri = props.getJwksUri();
            if (!jwksUri.startsWith("https://") && !jwksUri.startsWith("http://localhost")
                    && !jwksUri.startsWith("http://127.")) {
                throw new IllegalStateException(
                    "SECURITY: consent-manager.jwks-uri must use HTTPS in production. " +
                    "Current value uses HTTP which allows signing key interception: " + jwksUri +
                    "\nFor local development use http://localhost or http://127.x addresses. " +
                    "For production, use https://.");
            }
            if (!jwksUri.startsWith("https://")) {
                log.warn("JWT key source: RemoteJWKSet using HTTP URI (development only) — uri={}", jwksUri);
            } else {
                log.info("JWT key source: RemoteJWKSet (handles rotation) — uri={}", jwksUri);
            }
        } else if (hasJwkStr) {
            log.warn("JWT key source: static JWK string — key rotation NOT supported.");
        } else {
            log.warn("JWT key source: static JWK file — key rotation NOT supported.");
        }

        if (!props.isPlatformAuthServerEnabled()) {
            log.info("Platform auth server bridge: DISABLED " +
                     "Suitable for Epic / Cerner / Azure AD deployments.");
        } else {
            log.info("Platform auth server bridge: ENABLED (ajfhir.org platform mode).");
        }

        // F19: warn if FHIR sync will be unauthenticated
        String serviceToken = props.getFhirServiceToken();
        if (serviceToken == null || serviceToken.isBlank()) {
            log.warn("FHIR_SERVICE_TOKEN is not set — FHIR Consent resource sync will use " +
                     "no authentication. This is acceptable only if the FHIR server is " +
                     "on a private network with no auth requirement. " +
                     "Set FHIR_SERVICE_TOKEN for production.");
        } else {
            log.info("FHIR service token configured — FHIR sync will use Bearer authentication.");
        }
    }

    // ── Async executor ────────────────────────────────────────────────────

    @Bean(name = "consentAsyncExecutor")
    public Executor consentAsyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(16);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("consent-async-");
        executor.setRejectedExecutionHandler((r, e) ->
            log.error("Consent async task rejected — queue full. " +
                      "Consider increasing executor.maxPoolSize or reducing throughput."));
        executor.initialize();
        return executor;
    }
}
