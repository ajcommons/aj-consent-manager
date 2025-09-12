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
package com.ajfhir.consent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AJ FHIR Consent Manager — Community Edition
 *
 * <p>Open-source SMART on FHIR consent enforcement for HAPI FHIR servers.
 * Licensed under the GNU Lesser General Public License v3.0.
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
