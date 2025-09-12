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

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Typed configuration for the Consent Manager.
 * Bound from {@code application.yml} under prefix {@code consent-manager}.
 *
 * <h3>Portability properties</h3>
 * <ul>
 *   <li>{@link #jwksUri} — dynamic JWKS URI for key rotation support (Epic, Cerner)
 *   <li>{@link #patientClaimName} — configurable JWT claim for patient ID
 *   <li>{@link #actorClaimName} — configurable JWT claim for actor/client reference
 *   <li>{@link #platformAuthServerEnabled} — disables Spring Auth Server bridge for
 *       external auth server deployments (Epic, Cerner, Azure AD)
 * </ul>
 */
@Component
@ConfigurationProperties(prefix = "consent-manager")
public class ConsentManagerProperties {

    // ── FHIR ─────────────────────────────────────────────────────────────────

    private String fhirBaseUrl         = "http://localhost:8080/fhir";
    private String fhirServiceToken;

    // ── JWT key source (one of three options) ─────────────────────────────────

    /**
     * Dynamic JWKS URI — fetches signing keys live from the auth server.
     * Handles key rotation automatically. Recommended for production and
     * for external auth servers (Epic, Cerner).
     *
     * <p>Examples:
     * <ul>
     *   <li>ajfhir.org platform: {@code http://<auth-server>:9000/oauth2/jwks}
     *   <li>Epic: {@code https://fhir.epic.com/interconnect-fhir-oauth/.well-known/jwks}
     *   <li>Cerner: {@code https://authorization.cerner.com/tenants/{tenant}/oauth2/.well-known/jwks}
     * </ul>
     *
     * <p>Takes priority over {@code rsaPublicKeyJwk} and {@code rsaPublicKeyPath}
     * when non-blank.
     */
    private String jwksUri;

    /**
     * Static JWK JSON string — a single RSA public key.
     * Suitable for development and for the ajfhir.org platform where the
     * signing key is known and rotated manually.
     * Does NOT support automatic key rotation.
     */
    private String rsaPublicKeyJwk;

    /**
     * Path to a JWK JSON file — alternative to the JWK string.
     */
    private String rsaPublicKeyPath;

    // ── JWT claim mapping ─────────────────────────────────────────────────────

    /**
     * Name of the JWT claim that contains the FHIR Patient ID.
     *
     * <p>Defaults to {@code "patient"} — the claim name used by the ajfhir.org
     * platform auth server and by many SMART-compliant servers.
     *
     * <p>Epic: {@code "patient"} is present in the token <em>response body</em>
     * but NOT inside the JWT payload. Set to blank or use URL-extraction mode.
     * The interceptor falls back to extracting the patient ID from the FHIR
     * request URL when this claim returns null.
     */
    private String patientClaimName = "patient";

    /**
     * Name of the JWT claim that identifies the requesting client/actor.
     *
     * <p>Defaults to {@code "client_id"} — the claim name used by the ajfhir.org
     * platform auth server.
     *
     * <p>For Epic, use {@code "azp"} (authorized party) if available, or leave
     * blank to use the {@code aud} claim fallback (first audience value when
     * it looks like a client ID, not a URL).
     *
     * <p>The actor reference stored in consent records uses the prefix
     * {@code "Device/"} + the claim value.
     */
    private String actorClaimName = "client_id";

    // ── JWT validation ─────────────────────────────────────────────────────────

    /**
     * Expected {@code iss} claim value.
     * ajfhir.org platform: {@code http://<auth-server>:9000}
     * Epic: {@code https://fhir.epic.com/interconnect-fhir-oauth}
     * If blank: issuer is NOT validated (development only — logs a warning).
     */
    private String expectedIssuer;

    /**
     * Expected {@code aud} claim value.
     * ajfhir.org platform: FHIR server URL
     * Epic: your app's {@code client_id} registered in App Orchard
     * If blank: audience is NOT validated (development only — logs a warning).
     */
    private String expectedAudience;

    // ── Platform auth server bridge ────────────────────────────────────────────

    /**
     * Whether the Akhester platform auth server bridge is active.
     *
     * <p>Always {@code false} in the Community Edition — the OAuth2 consent
     * screen ({@code SmartConsentCustomizer}) and admin portal are Enterprise
     * features and are not present in this codebase.
     *
     * <p>When running the Enterprise Edition alongside Epic, Cerner, or Azure AD,
     * set to {@code false} so the consent manager enforces consent on every FHIR
     * request without attempting to manage the external auth server's OAuth2
     * consent store.
     */
    private boolean platformAuthServerEnabled = false;

    // ── CORS ─────────────────────────────────────────────────────────────────────

    /**
     * Allowed CORS origins for the FHIR servlet.
     * Configure via {@code CORS_ALLOWED_ORIGINS} environment variable or
     * {@code consent-manager.cors-allowed-origins} in {@code application.yml}.
     * Defaults to empty — configure explicitly for your deployment.
     */
    private java.util.List<String> corsAllowedOrigins = java.util.List.of();

    // ── CE Feature: Multi-issuer ───────────────────────────────────────────────

    /**
     * CE Feature — trusted JWT issuers in addition to {@link #expectedIssuer}.
     *
     * <p>Allows developers to test against multiple auth servers simultaneously
     * (e.g. Epic sandbox + local Keycloak) without restarting. Each value is
     * a URL that will be accepted as a valid {@code iss} claim.
     *
     * <p>When this list is non-empty, issuer validation accepts a token whose
     * {@code iss} matches either {@link #expectedIssuer} OR any entry in this list.
     * Each entry should have a corresponding entry in
     * {@link #trustedIssuerJwksUris} so the correct JWKS is fetched per issuer.
     *
     * <p>Example:
     * <pre>
     * consent-manager:
     *   expected-issuer: https://fhir.epic.com/interconnect-fhir-oauth
     *   trusted-issuers:
     *     - http://localhost:9000
     *     - https://authorization.cerner.com/tenants/my-tenant
     * </pre>
     */
    private java.util.List<String> trustedIssuers = new java.util.ArrayList<>();

    /**
     * JWKS URI per trusted issuer — parallel list to {@link #trustedIssuers}.
     * Index 0 in trustedIssuers maps to index 0 here.
     * If an issuer has no entry here, the global {@link #jwksUri} is used.
     *
     * <p>Example:
     * <pre>
     * consent-manager:
     *   trusted-issuers:
     *     - http://localhost:9000
     *   trusted-issuer-jwks-uris:
     *     - http://localhost:9000/oauth2/jwks
     * </pre>
     */
    private java.util.List<String> trustedIssuerJwksUris = new java.util.ArrayList<>();

    // ── CE Feature: Opaque token introspection ────────────────────────────────

    /**
     * CE Feature — RFC 7662 token introspection endpoint URI.
     *
     * <p>When set, the {@link com.ajfhir.consent.interceptor.TokenClaimsExtractor}
     * first attempts JWT parsing; if the token is not a valid JWT it falls back
     * to introspection at this endpoint. Required for Epic configurations that
     * issue opaque (non-JWT) access tokens.
     *
     * <p>Example:
     * <pre>
     * consent-manager:
     *   introspection-uri: https://fhir.epic.com/interconnect-fhir-oauth/oauth2/introspect
     *   introspection-client-id: my-app-client-id
     *   introspection-client-secret: ${INTROSPECTION_SECRET}
     * </pre>
     */
    private String introspectionUri;

    /** OAuth2 client ID used when calling the introspection endpoint. */
    private String introspectionClientId;

    /** OAuth2 client secret used when calling the introspection endpoint. */
    private String introspectionClientSecret;

    /** Timeout in seconds for introspection HTTP calls. Default 5. */
    private int introspectionTimeoutSeconds = 5;

    // ── CE Feature: Consent decision webhooks ─────────────────────────────────

    /**
     * CE Feature — outbound webhook URLs for consent lifecycle events.
     *
     * <p>When non-empty, an HTTP POST is sent to each URL after every consent
     * creation, update, revocation, and permit/deny decision. Useful for
     * invalidating caches, triggering UI notifications, or feeding downstream
     * systems without polling the REST API.
     *
     * <p>Example:
     * <pre>
     * consent-manager:
     *   webhook-urls:
     *     - https://myapp.example.com/hooks/consent
     * </pre>
     */
    private java.util.List<String> webhookUrls = new java.util.ArrayList<>();

    /**
     * Timeout in seconds for each webhook HTTP call. Default 5.
     * Webhooks are always {@code @Async} — this timeout only limits the
     * individual HTTP connection, not the calling thread.
     */
    private int webhookTimeoutSeconds = 5;

    // ── Policy defaults ────────────────────────────────────────────────────────

    private String  defaultPolicy            = "deny";
    // BUG-A FIX: code default changed false to match application.yml
    // Previously the code default (true) contradicted the application.yml
    // default (false), creating confusion: a deployer who removed the
    // YAML setting would get true in code, enabling a CE screen that does
    // not exist. CE always has this as false; true is an Enterprise feature.
    private boolean consentScreenEnabled     = false;
    private String  portalPath               = "/consent/portal";
    private String  regulatoryBasis          = "GDPR Art.9 · HTI-1/TEFCA · SMART App Launch v2.2";
    private int     defaultConsentPeriodDays = 365;

    // ── Getters / setters ──────────────────────────────────────────────────────

    public String  getFhirBaseUrl()                     { return fhirBaseUrl; }
    public void    setFhirBaseUrl(String v)             { fhirBaseUrl = v; }
    public String  getFhirServiceToken()                { return fhirServiceToken; }
    public void    setFhirServiceToken(String v)        { fhirServiceToken = v; }
    public String  getJwksUri()                         { return jwksUri; }
    public void    setJwksUri(String v)                 { jwksUri = v; }
    public String  getRsaPublicKeyJwk()                 { return rsaPublicKeyJwk; }
    public void    setRsaPublicKeyJwk(String v)         { rsaPublicKeyJwk = v; }
    public String  getRsaPublicKeyPath()                { return rsaPublicKeyPath; }
    public void    setRsaPublicKeyPath(String v)        { rsaPublicKeyPath = v; }
    public String  getPatientClaimName()                { return patientClaimName; }
    public void    setPatientClaimName(String v)        { patientClaimName = v; }
    public String  getActorClaimName()                  { return actorClaimName; }
    public void    setActorClaimName(String v)          { actorClaimName = v; }
    public String  getExpectedIssuer()                  { return expectedIssuer; }
    public void    setExpectedIssuer(String v)          { expectedIssuer = v; }
    public String  getExpectedAudience()                { return expectedAudience; }
    public void    setExpectedAudience(String v)        { expectedAudience = v; }
    public boolean isPlatformAuthServerEnabled()        { return platformAuthServerEnabled; }
    public void    setPlatformAuthServerEnabled(boolean v){ platformAuthServerEnabled = v; }
    public String  getDefaultPolicy()                   { return defaultPolicy; }
    public void    setDefaultPolicy(String v)           { defaultPolicy = v; }
    public boolean isConsentScreenEnabled()             { return consentScreenEnabled; }
    public void    setConsentScreenEnabled(boolean v)   { consentScreenEnabled = v; }
    public String  getPortalPath()                      { return portalPath; }
    public void    setPortalPath(String v)              { portalPath = v; }
    public String  getRegulatoryBasis()                 { return regulatoryBasis; }
    public void    setRegulatoryBasis(String v)         { regulatoryBasis = v; }
    public int     getDefaultConsentPeriodDays()        { return defaultConsentPeriodDays; }
    public void    setDefaultConsentPeriodDays(int v)   { defaultConsentPeriodDays = v; }
    public java.util.List<String> getCorsAllowedOrigins()            { return corsAllowedOrigins; }
    public void    setCorsAllowedOrigins(java.util.List<String> v)   { corsAllowedOrigins = v; }
    public java.util.List<String> getTrustedIssuers()                { return trustedIssuers; }
    public void    setTrustedIssuers(java.util.List<String> v)       { trustedIssuers = v; }
    public java.util.List<String> getTrustedIssuerJwksUris()         { return trustedIssuerJwksUris; }
    public void    setTrustedIssuerJwksUris(java.util.List<String> v){ trustedIssuerJwksUris = v; }
    public String  getIntrospectionUri()                             { return introspectionUri; }
    public void    setIntrospectionUri(String v)                     { introspectionUri = v; }
    public String  getIntrospectionClientId()                        { return introspectionClientId; }
    public void    setIntrospectionClientId(String v)                { introspectionClientId = v; }
    public String  getIntrospectionClientSecret()                    { return introspectionClientSecret; }
    public void    setIntrospectionClientSecret(String v)            { introspectionClientSecret = v; }
    public int     getIntrospectionTimeoutSeconds()                  { return introspectionTimeoutSeconds; }
    public void    setIntrospectionTimeoutSeconds(int v)             { introspectionTimeoutSeconds = v; }
    public java.util.List<String> getWebhookUrls()                   { return webhookUrls; }
    public void    setWebhookUrls(java.util.List<String> v)          { webhookUrls = v; }
    public int     getWebhookTimeoutSeconds()                        { return webhookTimeoutSeconds; }
    public void    setWebhookTimeoutSeconds(int v)                   { webhookTimeoutSeconds = v; }
    public boolean isWebhookIncludePatientId()                       { return webhookIncludePatientId; }
    public void    setWebhookIncludePatientId(boolean v)             { webhookIncludePatientId = v; }
}
