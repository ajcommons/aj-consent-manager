/*
 * AJ FHIR Consent Manager
 * Copyright 2026 AJCommons.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package com.ajfhir.consent.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.OAuthFlow;
import io.swagger.v3.oas.models.security.OAuthFlows;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * OpenAPI 3.0 specification configuration for the AJ FHIR Consent Manager REST API.
 *
 * <p>Exposes the spec at {@code /v3/api-docs} (JSON) and Swagger UI at
 * {@code /swagger-ui/index.html}. Both endpoints are permit-all in Chain 2
 * so developers can explore the API without authentication.
 *
 * <p>The spec documents the REST API only ({@code /api/consent/**}).
 * The patient portal ({@code /consent/portal/**}) and the FHIR endpoint
 * ({@code /fhir/**}) are excluded — the FHIR endpoint has its own HAPI
 * capability statement at {@code /fhir/metadata}.
 */
@Configuration
public class OpenApiConfig {

    @Value("${server.port:8080}")
    private int serverPort;

    /**
     * Read from pom.xml via Spring Boot resource filtering.
     * Defined in application.yml as: spring.application.version=@project.version@
     * This prevents the version from drifting out of sync with pom.xml on each release.
     */
    @Value("${spring.application.version:unknown}")
    private String applicationVersion;

    @Bean
    public OpenAPI consentManagerOpenApi() {
        return new OpenAPI()
            .info(new Info()
                .title("AJ FHIR Consent Manager — REST API")
                .version(applicationVersion)
                .description(
                    "SMART on FHIR v2.2 consent enforcement engine for HAPI FHIR.\n\n"
                    + "**Authentication:** All `/api/consent/**` endpoints require a "
                    + "Bearer JWT in the `Authorization` header. The JWT must carry a "
                    + "`roles` claim with one of: `CLINICIAN`, `ADMIN`, `SYSTEM`.\n\n"
                    + "**Consent evaluation** (`POST /api/consent/evaluate`) requires "
                    + "`SYSTEM` or `ADMIN`. All other endpoints require `CLINICIAN` or `ADMIN`.\n\n"
                    + "**Admin endpoints** (`/api/consent/admin/**`) require `ADMIN` only.")
                .license(new License()
                    .name("Apache License 2.0")
                    .url("https://www.apache.org/licenses/LICENSE-2.0"))
                .contact(new Contact()
                    .name("AJCommons.org")
                    .email("enterprise@ajcommons.org")
                    .url("https://ajcommons.org")))

            .servers(List.of(
                new Server()
                    .url("http://localhost:" + serverPort)
                    .description("Local development"),
                new Server()
                    .url("https://consent.your-deployment.example.com")
                    .description("Production (replace with actual URL)")))

            // Security scheme: Bearer JWT (SMART on FHIR)
            .components(new Components()
                .addSecuritySchemes("bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "SMART on FHIR JWT. Must contain a `roles` claim with "
                            + "`CLINICIAN`, `ADMIN`, or `SYSTEM`. "
                            + "Obtain from your auth server's token endpoint."))
                // Optional: SMART v2.2 OAuth2 authorization code flow for Swagger UI
                .addSecuritySchemes("smartAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.OAUTH2)
                        .description("SMART on FHIR OAuth2 (authorization code)")
                        .flows(new OAuthFlows()
                            .authorizationCode(new OAuthFlow()
                                .authorizationUrl("${consent-manager.authorization-url:http://localhost:9000/oauth2/authorize}")
                                .tokenUrl("${consent-manager.token-url:http://localhost:9000/oauth2/token}")))))

            // Apply Bearer auth globally — individual operations may override
            .addSecurityItem(new SecurityRequirement().addList("bearerAuth"));
    }
}
