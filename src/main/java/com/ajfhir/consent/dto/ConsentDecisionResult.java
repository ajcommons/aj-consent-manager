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
package com.ajfhir.consent.dto;

/**
 * Immutable result of a consent evaluation decision.
 * Returned by {@link com.ajfhir.consent.service.ConsentService#evaluate}.
 */
public final class ConsentDecisionResult {

    private final boolean permitted;
    private final Long    consentRecordId;
    private final String  provisionType;
    private final String  reason;
    private final String  regulatoryBasis;

    private ConsentDecisionResult(Builder b) {
        this.permitted       = b.permitted;
        this.consentRecordId = b.consentRecordId;
        this.provisionType   = b.provisionType;
        this.reason          = b.reason;
        this.regulatoryBasis = b.regulatoryBasis;
    }

    public boolean isPermitted()        { return permitted; }
    public Long    getConsentRecordId() { return consentRecordId; }
    public String  getProvisionType()   { return provisionType; }
    public String  getReason()          { return reason; }
    public String  getRegulatoryBasis() { return regulatoryBasis; }

    public static Builder builder() { return new Builder(); }

    public static class Builder {
        private boolean permitted;
        private Long    consentRecordId;
        private String  provisionType;
        private String  reason;
        private String  regulatoryBasis;

        public Builder permitted(boolean v)        { this.permitted = v;       return this; }
        public Builder consentRecordId(Long v)     { this.consentRecordId = v; return this; }
        public Builder provisionType(String v)     { this.provisionType = v;   return this; }
        public Builder reason(String v)            { this.reason = v;          return this; }
        public Builder regulatoryBasis(String v)   { this.regulatoryBasis = v; return this; }
        public ConsentDecisionResult build()       { return new ConsentDecisionResult(this); }
    }

    @Override
    public String toString() {
        return "ConsentDecisionResult{permitted=" + permitted
            + ", consentRecordId=" + consentRecordId
            + ", provisionType='" + provisionType + "'"
            + ", reason='" + reason + "'}";
    }
}
