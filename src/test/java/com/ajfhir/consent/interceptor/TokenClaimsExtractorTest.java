/*
 * AJ FHIR Consent Manager — Community Edition
 * Copyright 2026 AKHester Technologies (ajfhir.org)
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
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 *
 * For commercial licensing (proprietary modifications, Enterprise Edition,
 * HIPAA BAA): https://akhester.com or enterprise@ajfhir.org
 */
package com.ajfhir.consent.interceptor;

import com.ajfhir.consent.config.ConsentManagerProperties;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * TokenClaimsExtractor unit tests — updated for portability changes (v1.2).
 *
 * New test coverage:
 * - Configurable patient claim name (patientClaimName property)
 * - Blank patient claim returns empty string (Epic behaviour)
 * - Actor resolution priority: configured claim → azp → aud[0] non-URL → sub → UNKNOWN
 * - aud[0] used as actor only when it looks like a client ID (not a URL)
 * - break_glass / purpose_of_use graceful degradation when absent
 */
class TokenClaimsExtractorTest {

    private static final String ISSUER   = "https://auth.example-health.org";
    private static final String AUDIENCE = "https://fhir.example-health.org";
    private static final String PATIENT  = "patient-123";
    private static final String CLIENT   = "my-smart-app";

    private RSAKey       rsaKey;
    private RSAKey       otherKey;
    private RSASSASigner signer;

    @BeforeEach
    void setUp() throws Exception {
        rsaKey   = new RSAKeyGenerator(2048).keyID("test-key").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("other-key").generate();
        signer   = new RSASSASigner(rsaKey);
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private String sign(JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test-key").build(),
            claims);
        jwt.sign(signer);
        return jwt.serialize();
    }

    private String validToken() throws Exception {
        return sign(new JWTClaimsSet.Builder()
            .subject("dr-smith")
            .issuer(ISSUER)
            .audience(AUDIENCE)
            .expirationTime(new Date(System.currentTimeMillis() + 60_000))
            .issueTime(new Date())
            .claim("patient",   PATIENT)
            .claim("client_id", CLIENT)
            .claim("scope",     "patient/Observation.rs patient/Patient.rs")
            .build());
    }

    /** AJ FHIR platform extractor — patient=patient, actor=client_id, strict iss+aud. */
    private TokenClaimsExtractor ajFhirExtractor() {
        ConsentManagerProperties props = new ConsentManagerProperties();
        props.setExpectedIssuer(ISSUER);
        props.setExpectedAudience(AUDIENCE);
        props.setPatientClaimName("patient");
        props.setActorClaimName("client_id");
        return new TokenClaimsExtractor(rsaKey, props);
    }

    /** Extractor with blank iss/aud validation (dev/test mode). */
    private TokenClaimsExtractor lenientExtractor() {
        ConsentManagerProperties props = new ConsentManagerProperties();
        props.setExpectedIssuer("");
        props.setExpectedAudience("");
        props.setPatientClaimName("patient");
        props.setActorClaimName("client_id");
        return new TokenClaimsExtractor(rsaKey, props);
    }

    // ── Happy path ────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Valid token — AJ FHIR platform")
    class ValidToken {

        @Test
        @DisplayName("extracts patientId with Patient/ prefix")
        void extract_patientIdWithPrefix() throws Exception {
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.patientId()).isEqualTo("Patient/" + PATIENT);
        }

        @Test
        @DisplayName("extracts actorReference as Device/{client_id}")
        void extract_actorAsDevice() throws Exception {
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.actorReference()).isEqualTo("Device/" + CLIENT);
        }

        @Test
        @DisplayName("patientId already prefixed is not double-prefixed")
        void extract_alreadyPrefixed() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", "Patient/patient-123")
                .claim("client_id", CLIENT)
                .build());
            assertThat(ajFhirExtractor().extract(token).patientId())
                .isEqualTo("Patient/patient-123");
        }
    }

    // ── Portability: configurable patient claim ────────────────────────────

    @Nested
    @DisplayName("Configurable patient claim (portability)")
    class PatientClaimConfig {

        @Test
        @DisplayName("blank patientClaimName returns empty patientId (Epic behaviour)")
        void blank_patientClaim_returnsEmpty() throws Exception {
            // Epic: patient is NOT in JWT payload — it's in the token response body.
            // TokenClaimsExtractor must return empty; interceptor then reads URL.
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setExpectedIssuer(ISSUER);
            props.setExpectedAudience(AUDIENCE);
            props.setPatientClaimName(""); // blank = no patient claim in JWT
            props.setActorClaimName("client_id");
            TokenClaimsExtractor ex = new TokenClaimsExtractor(rsaKey, props);

            String token = sign(new JWTClaimsSet.Builder()
                .subject("clinician").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                // No patient claim — simulating Epic JWT
                .claim("client_id", CLIENT)
                .build());

            var claims = ex.extract(token);
            assertThat(claims.patientId())
                .as("Empty patient claim should yield empty string for URL fallback")
                .isEmpty();
        }

        @Test
        @DisplayName("custom patient claim name is read correctly")
        void custom_patientClaimName() throws Exception {
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setExpectedIssuer(ISSUER);
            props.setExpectedAudience(AUDIENCE);
            props.setPatientClaimName("fhir_patient"); // non-standard name
            props.setActorClaimName("client_id");
            TokenClaimsExtractor ex = new TokenClaimsExtractor(rsaKey, props);

            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("fhir_patient", "ePatient-9999")
                .claim("client_id", CLIENT)
                .build());

            assertThat(ex.extract(token).patientId()).isEqualTo("Patient/ePatient-9999");
        }
    }

    // ── Portability: actor resolution priority ─────────────────────────────

    @Nested
    @DisplayName("Actor reference resolution priority (portability)")
    class ActorResolution {

        @Test
        @DisplayName("uses configured actor claim when present (AJ FHIR: client_id)")
        void uses_configuredActorClaim() throws Exception {
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.actorReference()).isEqualTo("Device/" + CLIENT);
        }

        @Test
        @DisplayName("falls back to azp when configured claim absent")
        void fallback_toAzp() throws Exception {
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setExpectedIssuer(ISSUER);
            props.setExpectedAudience(AUDIENCE);
            props.setPatientClaimName("patient");
            props.setActorClaimName("client_id"); // not in token
            TokenClaimsExtractor ex = new TokenClaimsExtractor(rsaKey, props);

            String token = sign(new JWTClaimsSet.Builder()
                .subject("clinician").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT)
                .claim("azp", "my-app-client") // azp present, client_id absent
                .build());

            assertThat(ex.extract(token).actorReference()).isEqualTo("Device/my-app-client");
        }

        @Test
        @DisplayName("uses aud[0] as actor when it looks like a client ID (Epic pattern)")
        void uses_aud_asActorId_whenNotUrl() throws Exception {
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setExpectedIssuer("");  // blank for test simplicity
            props.setExpectedAudience(""); // blank — let aud[0] be the client ID
            props.setPatientClaimName("patient");
            props.setActorClaimName("client_id"); // not in token
            TokenClaimsExtractor ex = new TokenClaimsExtractor(rsaKey, props);

            // Epic pattern: aud = client_id string (not a URL)
            String token = sign(new JWTClaimsSet.Builder()
                .subject("clinician")
                .audience("epic-client-id-12345") // looks like a client ID
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT)
                .build());

            assertThat(ex.extract(token).actorReference()).isEqualTo("Device/epic-client-id-12345");
        }

        @Test
        @DisplayName("does NOT use aud as actor when aud is a URL (FHIR server URL)")
        void skips_aud_whenUrl() throws Exception {
            ConsentManagerProperties props = new ConsentManagerProperties();
            props.setExpectedIssuer(ISSUER);
            props.setExpectedAudience(AUDIENCE);
            props.setPatientClaimName("patient");
            props.setActorClaimName("client_id"); // not in token
            TokenClaimsExtractor ex = new TokenClaimsExtractor(rsaKey, props);

            // aud is a FHIR server URL — should not be used as actor
            // falls back to sub
            String token = sign(new JWTClaimsSet.Builder()
                .subject("eUser-12345").issuer(ISSUER).audience(AUDIENCE) // AUDIENCE is https://...
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT)
                // no client_id, no azp
                .build());

            var claims = ex.extract(token);
            // Should fall through to sub
            assertThat(claims.actorReference()).isEqualTo("eUser-12345");
            assertThat(claims.actorReference()).doesNotStartWith("Device/");
        }

        @Test
        @DisplayName("falls back to sub when no actor claim available")
        void fallback_toSub() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("dr-fallback").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT)
                // no client_id, no azp
                .build());

            var claims = ajFhirExtractor().extract(token);
            assertThat(claims.actorReference()).isEqualTo("dr-fallback");
        }
    }

    // ── Portability: break_glass / purpose_of_use ─────────────────────────

    @Nested
    @DisplayName("Optional platform claims (portability)")
    class OptionalPlatformClaims {

        @Test
        @DisplayName("breakGlass=false when claim absent (external auth server)")
        void breakGlass_falseWhenAbsent() throws Exception {
            // Epic tokens never contain break_glass — should be false, not crash
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.breakGlass()).isFalse();
        }

        @Test
        @DisplayName("breakGlass=true when claim present (AJ FHIR platform)")
        void breakGlass_trueWhenPresent() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("dr-smith").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT)
                .claim("break_glass", true)
                .claim("emergency_reason", "Patient unresponsive")
                .build());

            var claims = ajFhirExtractor().extract(token);
            assertThat(claims.breakGlass()).isTrue();
            assertThat(claims.emergencyReason()).isEqualTo("Patient unresponsive");
        }

        @Test
        @DisplayName("purposeOfUse is null when absent (external auth server)")
        void purposeOfUse_nullWhenAbsent() throws Exception {
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.purposeOfUse()).isNull();
        }

        @Test
        @DisplayName("purposeOfUse is extracted when present")
        void purposeOfUse_extracted() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("dr-smith").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT)
                .claim("purpose_of_use", "RESEARCH")
                .build());

            assertThat(ajFhirExtractor().extract(token).purposeOfUse()).isEqualTo("RESEARCH");
        }
    }

    // ── Signature validation ───────────────────────────────────────────────

    @Nested
    @DisplayName("Signature validation")
    class SignatureValidation {

        @Test
        @DisplayName("rejects token signed with wrong key")
        void reject_wrongKey() throws Exception {
            RSASSASigner otherSigner = new RSASSASigner(otherKey);
            JWTClaimsSet cs = new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT)
                .build();
            SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).build(), cs);
            jwt.sign(otherSigner);

            assertThatThrownBy(() -> ajFhirExtractor().extract(jwt.serialize()))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }
    }

    // ── Expiry ────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("Expiry validation")
    class ExpiryValidation {

        @Test
        @DisplayName("rejects expired token")
        void reject_expired() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() - 10_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT)
                .build());

            assertThatThrownBy(() -> ajFhirExtractor().extract(token))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }
    }

    // ── Issuer / audience validation ─────────────────────────────────────

    @Nested
    @DisplayName("Issuer and audience validation")
    class IssuerAudienceValidation {

        @Test @DisplayName("rejects token with wrong issuer")
        void reject_wrongIssuer() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer("https://evil.example.com").audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatThrownBy(() -> ajFhirExtractor().extract(token))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }

        @Test @DisplayName("rejects token with wrong audience")
        void reject_wrongAudience() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience("https://other.com")
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatThrownBy(() -> ajFhirExtractor().extract(token))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }

        @Test @DisplayName("skips iss/aud checks when both blank (dev mode)")
        void skip_issAudChecks_whenBlank() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer("https://any.com").audience("https://anyone.com")
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatNoException().isThrownBy(() -> lenientExtractor().extract(token));
        }

        @Test @DisplayName("accepts token when audience list contains expected audience")
        void accept_audienceInList() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER)
                .audience(List.of(AUDIENCE, "https://other.com"))
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatNoException().isThrownBy(() -> ajFhirExtractor().extract(token));
        }
    }

    // ── Required claims ───────────────────────────────────────────────────

    @Nested
    @DisplayName("Required claims")
    class RequiredClaims {

        @Test @DisplayName("rejects token missing sub")
        void reject_missingSub() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                .issueTime(new Date())
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatThrownBy(() -> ajFhirExtractor().extract(token))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }

        @Test @DisplayName("rejects token missing iat")
        void reject_missingIat() throws Exception {
            String token = sign(new JWTClaimsSet.Builder()
                .subject("s").issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new Date(System.currentTimeMillis() + 60_000))
                // no issueTime
                .claim("patient", PATIENT).claim("client_id", CLIENT).build());
            assertThatThrownBy(() -> ajFhirExtractor().extract(token))
                .isInstanceOf(TokenClaimsExtractor.TokenExtractionException.class);
        }
    }
    // ── Fix 4: EC algorithm (Azure AD / ES256) regression ─────────────────

    @Nested @DisplayName("EC algorithm support (Fix 4 — Azure AD ES256)")
    class EcAlgorithmSupport {

        @Test @DisplayName("RSA tokens still work after adding EC support (regression)")
        void rsa_stillWorks_afterEcAdded() throws Exception {
            // Regression: adding EC selector must not break RSA token validation
            var claims = ajFhirExtractor().extract(validToken());
            assertThat(claims.patientId()).isEqualTo("Patient/" + PATIENT);
            assertThat(claims.actorReference()).isEqualTo("Device/" + CLIENT);
        }

        @Test @DisplayName("RS384 token (Cerner) is accepted by the composite selector")
        void rs384_accepted() throws Exception {
            // Cerner uses RS384 — verify the composite selector accepts it
            com.nimbusds.jose.jwk.RSAKey rs384Key =
                new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048)
                    .keyID("cerner-key").generate();
            com.nimbusds.jose.crypto.RSASSASigner rs384Signer =
                new com.nimbusds.jose.crypto.RSASSASigner(rs384Key);

            com.nimbusds.jwt.JWTClaimsSet cs = new com.nimbusds.jwt.JWTClaimsSet.Builder()
                .subject("cerner-clinician")
                .issuer(ISSUER).audience(AUDIENCE)
                .expirationTime(new java.util.Date(System.currentTimeMillis() + 60_000))
                .issueTime(new java.util.Date())
                .claim("patient", PATIENT)
                .claim("client_id", CLIENT)
                .build();

            com.nimbusds.jwt.SignedJWT jwt = new com.nimbusds.jwt.SignedJWT(
                new com.nimbusds.jose.JWSHeader.Builder(
                    com.nimbusds.jose.JWSAlgorithm.RS384).keyID("cerner-key").build(),
                cs);
            jwt.sign(rs384Signer);

            // Build extractor using the Cerner RS384 key
            com.ajfhir.consent.config.ConsentManagerProperties props =
                new com.ajfhir.consent.config.ConsentManagerProperties();
            props.setExpectedIssuer(ISSUER);
            props.setExpectedAudience(AUDIENCE);
            props.setPatientClaimName("patient");
            props.setActorClaimName("client_id");
            props.setRsaPublicKeyJwk(rs384Key.toPublicJWK().toJSONString());

            TokenClaimsExtractor cernerExtractor = new TokenClaimsExtractor(rs384Key, props);
            var cernerClaims = cernerExtractor.extract(jwt.serialize());

            assertThat(cernerClaims.patientId()).isEqualTo("Patient/" + PATIENT);
            assertThat(cernerClaims.actorReference()).isEqualTo("Device/" + CLIENT);
        }
    }


    // ── OBS-B: all processor exceptions collected in extract() ────────────

    @Nested
    class MultiProcessorExceptionCollectionTest {

        @Test
        void extract_allProcessorsFail_throwsTokenExtractionException() {
            // With an invalid token, all processors should fail and
            // TokenExtractionException should be thrown (not NPE or other error).
            // OBS-B: previously only the last exception was logged; this test
            // verifies the method still throws correctly after the fix.
            assertThatThrownBy(() -> extractor.extract("not.a.valid.jwt"))
                .isInstanceOf(
                    com.ajfhir.consent.interceptor.TokenClaimsExtractor.TokenExtractionException.class)
                .hasMessage("Authentication failed");
        }
    }

}