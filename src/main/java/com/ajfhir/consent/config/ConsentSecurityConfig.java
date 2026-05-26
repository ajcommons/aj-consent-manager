/*
 * AJ FHIR Consent Manager
 * Copyright 2026 AJCommons.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.ajfhir.consent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;

import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

/**
 * Spring Security configuration — Community Edition.
 *
 * <p>Three security filter chains in priority order:
 * <ol>
 *   <li>{@code fhirApiSecurity} (order 1) — {@code /fhir/**}:
 *       stateless JWT, no CSRF. Consent enforcement runs at the HAPI layer.
 *   <li>{@code restApiSecurity} (order 2) — {@code /api/**}:
 *       stateless JWT with role-based access (CLINICIAN, ADMIN, SYSTEM).
 *   <li>{@code portalSecurity} (order 3) — {@code /consent/portal/**}:
 *       session-based OAuth2 login, CSRF enabled.
 *       Patients authenticate before accessing their consent dashboard.
 * </ol>
 *
 * <p>The OAuth2 consent screen ({@code /oauth2/consent}) and
 * {@code SmartConsentCustomizer} are not included in the Community Edition.
 * They are available in the Enterprise Edition: <a href="https://akhester.com">akhester.com</a>.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
public class ConsentSecurityConfig {

    // ── JWT authority converter ───────────────────────────────────────────
    //
    // Spring's default JWT processing maps the "scope"/"scp" claim to
    // SCOPE_* authorities. The REST API requires ROLE_CLINICIAN / ROLE_ADMIN /
    // ROLE_SYSTEM. This converter reads a "roles" claim from the JWT and maps
    // each value to a ROLE_* authority so hasRole() checks work correctly.
    //
    // Your auth server must emit a "roles" claim, e.g.:
    //   { "roles": ["CLINICIAN"] }
    //
    // For Epic/Cerner tokens (which do not carry a "roles" claim), the REST API
    // should be called with a service account token from your own auth server
    // rather than the patient's SMART access token.

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter rolesConverter = new JwtGrantedAuthoritiesConverter();
        rolesConverter.setAuthoritiesClaimName("roles");
        rolesConverter.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(rolesConverter);
        return converter;
    }

    // ── Chain 1: FHIR endpoint — stateless JWT ─────────────────────────────

    @Bean
    @Order(1)
    public SecurityFilterChain fhirApiSecurity(HttpSecurity http,
                                                JwtAuthenticationConverter jwtConverter) throws Exception {
        http
            .securityMatcher("/fhir/**")
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/fhir/metadata").permitAll()
                .anyRequest().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)));
        return http.build();
    }

    // ── Chain 2: REST API — stateless JWT with roles ───────────────────────

    @Bean
    @Order(2)
    public SecurityFilterChain restApiSecurity(HttpSecurity http,
                                                JwtAuthenticationConverter jwtConverter) throws Exception {
        http
            .securityMatcher("/api/**")
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Swagger UI and OpenAPI spec — permit-all for developer convenience.
                // These endpoints expose no sensitive data (no patient records).
                // Disable in production if you don't want the spec publicly visible
                // by setting springdoc.swagger-ui.enabled=false in application.yml.
                .requestMatchers("/v3/api-docs/**", "/swagger-ui/**",
                                 "/swagger-ui/index.html").permitAll()
                // SEC-A FIX: /api/consent/admin/** must come BEFORE /api/consent/**.
                // Spring Security evaluates rules in declaration order, stopping at the first
                // match. Previously, GET /api/consent/** (CLINICIAN|ADMIN) matched first,
                // making the /api/consent/admin/** (ADMIN-only) rule unreachable for GET.
                // @PreAuthorize on controller methods was the only working guard — correct
                // but fragile. Now the filter chain enforces ADMIN-only at both layers.
                .requestMatchers("/api/consent/admin/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/consent/evaluate").hasAnyRole("ADMIN","SYSTEM")
                .requestMatchers(HttpMethod.POST, "/api/consent/*/revoke").hasAnyRole("CLINICIAN","ADMIN")
                .requestMatchers(HttpMethod.GET,  "/api/consent/**").hasAnyRole("CLINICIAN","ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/consent").hasAnyRole("CLINICIAN","ADMIN")
                .requestMatchers(HttpMethod.PUT,  "/api/consent/**").hasAnyRole("CLINICIAN","ADMIN")
                .anyRequest().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)));
        return http.build();
    }

    // ── Chain 3: Patient portal — session-based OAuth2 login ──────────────

    @Bean
    @Order(3)
    public SecurityFilterChain portalSecurity(HttpSecurity http) throws Exception {
        http
            .securityMatcher("/consent/**", "/login/**", "/logout", "/error")
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/consent/portal/**").authenticated()
                .requestMatchers("/login/**", "/error").permitAll()
                .anyRequest().authenticated()
            )
            // MINOR-1 FIX: removed ignoringRequestMatchers("/fhir/**", "/api/**").
            // /fhir/** and /api/** are handled by Chains 1 and 2 which already call
            // csrf.disable(). This chain's securityMatcher ensures /fhir/** and /api/**
            // never reach Chain 3, making ignoringRequestMatchers redundant and confusing.
            .csrf(csrf -> csrf
                // CSRF enabled for portal — session-based forms require it.
                // /fhir/** and /api/** never reach this chain (see securityMatcher above).
                .ignoringRequestMatchers("/login/**") // login form posts are pre-auth
            )
            .oauth2Login(oauth2 -> oauth2
                .loginPage("/login")
                .defaultSuccessUrl("/consent/portal", true)
                .failureUrl("/login?error=true")
            )
            .logout(logout -> logout
                .logoutRequestMatcher(new AntPathRequestMatcher("/logout"))
                .logoutSuccessUrl("/login?logout=true")
                .invalidateHttpSession(true)
                .clearAuthentication(true)
            )
            .sessionManagement(sm -> sm
                .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                .maximumSessions(5)
            );
        return http.build();
    }

    // ── Chain 4: Actuator ──────────────────────────────────────────────────

    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    @Bean
    @Order(4)
    public SecurityFilterChain actuatorSecurity(HttpSecurity http,
                                                 JwtAuthenticationConverter jwtConverter) throws Exception {
        http
            .securityMatcher("/actuator/**")
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(auth -> auth
                // OBS-2: permitAll() for health is evaluated BEFORE the JWT filter runs.
                // Spring Security short-circuits on the first matching rule; a request for
                // /actuator/health is permitted immediately without validating any Bearer token.
                // The oauth2ResourceServer configuration below applies only to actuator paths
                // that reach the anyRequest().hasRole("ADMIN") rule (e.g. /actuator/prometheus).
                // This is correct — do not remove oauth2ResourceServer to "fix" this.
                .requestMatchers("/actuator/health").permitAll()
                .anyRequest().hasRole("ADMIN")
            )
            // Use the same jwtConverter as the other chains so ROLE_ADMIN
            // is correctly resolved from the 'roles' claim.
            // Customizer.withDefaults() maps 'scope'→SCOPE_* which never matches hasRole('ADMIN').
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)));
        return http.build();
    }
}
