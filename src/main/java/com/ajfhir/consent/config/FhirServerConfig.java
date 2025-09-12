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
import ca.uhn.fhir.rest.server.RestfulServer;
import ca.uhn.fhir.rest.server.interceptor.CorsInterceptor;
import ca.uhn.fhir.rest.server.interceptor.ResponseHighlighterInterceptor;
import com.ajfhir.consent.interceptor.ConsentEnforcementInterceptor;
import com.ajfhir.consent.interceptor.ConsentFhirWriteInterceptor;
import jakarta.servlet.annotation.WebServlet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;

import java.util.List;

/**
 * Item 6 — HAPI FHIR server configuration.
 *
 * <p>Registers the Consent Manager interceptors on a HAPI {@link RestfulServer}
 * and exposes it at {@code /fhir/*}. This configuration is used when the
 * Consent Manager runs as a standalone FHIR endpoint alongside HAPI FHIR JPA.
 *
 * <p>Interceptor registration order matters:
 * <ol>
 *   <li>{@link ConsentEnforcementInterceptor} — runs BEFORE the request is processed.
 *       Fires on {@code SERVER_INCOMING_REQUEST_PRE_HANDLED}. Denies requests
 *       that lack valid consent.
 *   <li>{@link ConsentFhirWriteInterceptor} — runs AFTER HAPI persists a resource.
 *       Fires on {@code STORAGE_PRECOMMIT_RESOURCE_CREATED/UPDATED/DELETED}.
 *       Keeps the JPA consent cache in sync.
 * </ol>
 *
 * <p>When deploying as a plugin into an existing HAPI FHIR JPA server instead
 * of standalone, call {@link #registerInterceptors(RestfulServer)} from the
 * HAPI server's own configuration class instead of using this bean.
 */
@Configuration
public class FhirServerConfig {

    private static final Logger log = LoggerFactory.getLogger(FhirServerConfig.class);

    private final ConsentEnforcementInterceptor enforcementInterceptor;
    private final ConsentFhirWriteInterceptor   writeInterceptor;
    private final FhirContext                   fhirContext;
    private final ConsentManagerProperties      props;

    public FhirServerConfig(ConsentEnforcementInterceptor enforcementInterceptor,
                             ConsentFhirWriteInterceptor writeInterceptor,
                             FhirContext fhirContext,
                             ConsentManagerProperties props) {
        this.enforcementInterceptor = enforcementInterceptor;
        this.writeInterceptor       = writeInterceptor;
        this.fhirContext            = fhirContext;
        this.props                  = props;
    }

    /**
     * Registers the HAPI FHIR servlet at {@code /fhir/*}.
     *
     * <p>When used as a plugin (not standalone), comment out this bean
     * and call {@link #registerInterceptors(RestfulServer)} directly.
     */
    @Bean
    public ServletRegistrationBean<ConsentFhirServlet> fhirServletRegistration() {
        // BUG-C1 FIX: pass `props` explicitly — ConsentFhirServlet is a static inner
        // class and cannot access the outer FhirServerConfig instance field directly.
        ConsentFhirServlet servlet = new ConsentFhirServlet(
            fhirContext, enforcementInterceptor, writeInterceptor, props);
        ServletRegistrationBean<ConsentFhirServlet> bean =
            new ServletRegistrationBean<>(servlet, "/fhir/*");
        bean.setLoadOnStartup(1);
        log.info("HAPI FHIR servlet registered at /fhir/*");
        return bean;
    }

    /**
     * Registers both interceptors on an existing HAPI RestfulServer.
     * Call this from the HAPI server's configuration when using as a plugin.
     *
     * @param server the HAPI RestfulServer to configure
     */
    public void registerInterceptors(RestfulServer server) {
        // 1. Consent enforcement — fires on every incoming request
        server.registerInterceptor(enforcementInterceptor);
        log.info("Registered ConsentEnforcementInterceptor");

        // 2. Write sync — fires after HAPI persists a Consent resource
        server.registerInterceptor(writeInterceptor);
        log.info("Registered ConsentFhirWriteInterceptor");
    }

    // ── Inner servlet class ────────────────────────────────────────────────

    @WebServlet(urlPatterns = "/fhir/*", displayName = "AJ FHIR Consent Server")
    public static class ConsentFhirServlet extends RestfulServer {

        private final ConsentEnforcementInterceptor enforcementInterceptor;
        private final ConsentFhirWriteInterceptor   writeInterceptor;
        // BUG-C1 FIX: static inner class must hold its own reference to props —
        // it cannot access the outer FhirServerConfig instance field.
        private final ConsentManagerProperties      props;

        public ConsentFhirServlet(FhirContext ctx,
                                   ConsentEnforcementInterceptor ei,
                                   ConsentFhirWriteInterceptor wi,
                                   ConsentManagerProperties props) {
            super(ctx);
            this.enforcementInterceptor = ei;
            this.writeInterceptor       = wi;
            this.props                  = props;
        }

        @Override
        protected void initialize() {
            // Register interceptors directly — no outer instance needed
            registerInterceptor(enforcementInterceptor);
            registerInterceptor(writeInterceptor);

            // CORS — configured via consent-manager.cors-allowed-origins property
            CorsInterceptor cors = new CorsInterceptor();
            CorsConfiguration corsConfig = new CorsConfiguration();
            // SEC-11: Only HTTPS origins in production.
            // Add http://localhost:* origins in a dev profile via environment override.
            // OBS-1 FIX: only configure CORS when origins are explicitly set.
            // setAllowCredentials(true) with an empty allowedOrigins list produces a
            // broken CORS config — no Access-Control-Allow-Origin header is sent,
            // silently blocking all cross-origin requests. Empty origins = CORS disabled.
            java.util.List<String> origins = props.getCorsAllowedOrigins();
            if (origins != null && !origins.isEmpty()) {
                corsConfig.setAllowedOrigins(origins);
                corsConfig.setAllowedMethods(List.of("GET","POST","PUT","PATCH","DELETE","OPTIONS"));
                corsConfig.setAllowedHeaders(List.of("Authorization","Content-Type","Accept"));
                // Credentials=true requires explicit origins (not wildcard).
                // Safe because origins list is never ["*"] — validated by setAllowedOrigins().
                corsConfig.setAllowCredentials(true);
                log.info("CORS enabled — {} origin(s) configured", origins.size());
            } else {
                log.info("CORS disabled — set consent-manager.cors-allowed-origins to enable");
            }
            cors.setConfig(corsConfig);
            registerInterceptor(cors);

            // Pretty-print HTML for browser-based testing
            registerInterceptor(new ResponseHighlighterInterceptor());

            log.info("AJ FHIR Consent Server initialised — FHIR R4, CORS enabled");
        }
    }
}
