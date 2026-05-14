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
package com.ajfhir.consent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AJ FHIR Consent Manager — Community Edition
 *
 * <p>Open-source SMART on FHIR consent enforcement for HAPI FHIR servers.
 * Licensed under the Apache License 2.0.
 * Project home: https://ajfhir.org/consent-manager
 *
 * <p>Provides:
 * <ul>
 *   <li>HAPI FHIR interceptor — {@code ConsentEnforcementInterceptor}
 *   <li>FHIR R4 Consent resource mapper and HAPI JPA sync
 *   <li>IHE ATNA-compliant audit trail (async, non-blocking)
 *   <li>Patient portal for consent dashboard, history, and revocation
 *   <li>REST API for Consent CRUD and on-demand decision evaluation
 * </ul>
 *
 * <p>Regulatory coverage: HIPAA, HTI-1/TEFCA, GDPR/EHDS, DISHA,
 * My Health Record Act 2012.
 *
 * <p>Version: 1.0.0
 */
@SpringBootApplication
public class ConsentManagerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConsentManagerApplication.class, args);
    }
}
