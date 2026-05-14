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
