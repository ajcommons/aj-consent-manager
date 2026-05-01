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
package com.ajfhir.consent.model;

import jakarta.persistence.*;
import org.hibernate.annotations.BatchSize;
import jakarta.validation.constraints.NotNull;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * T1 — ConsentRecord JPA entity.
 *
 * <p>Mirrors the FHIR R4 Consent resource structure stored relationally
 * for fast interceptor lookups.
 *
 * <p>Regulatory coverage:
 * HIPAA § 164.508 · HTI-1/TEFCA · GDPR Art.9 · DISHA · My Health Record Act 2012
 */
@Entity
@Table(
    name = "consent_record",
    indexes = {
        @Index(name = "idx_consent_patient", columnList = "patient_id"),
        @Index(name = "idx_consent_status",  columnList = "status"),
        @Index(name = "idx_consent_actor",   columnList = "actor_reference"),
        @Index(name = "idx_consent_fhir_id", columnList = "fhir_consent_id", unique = true),
    }
)
public class ConsentRecord {

    // ── Identifiers ───────────────────────────────────────────────────────

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Optimistic locking — prevents concurrent update conflicts. */
    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "fhir_consent_id", unique = true)
    private String fhirConsentId;

    // ── Patient & actor ───────────────────────────────────────────────────

    /**
     * FHIR Patient reference, e.g. {@code "Patient/patient-123"}.
     * NULL for {@code user/} and {@code system/} context records where
     * the consent applies to all patients the actor can access.
     */
    @Column(name = "patient_id")
    private String patientId;

    @Column(name = "actor_reference")
    private String actorReference;

    /**
     * SMART v2.2 scope context discriminator.
     * "patient" = tied to patientId; "user" = any patient for this actor;
     * "system" = backend service access.
     */
    @Column(name = "scope_context", nullable = false, length = 10)
    private String scopeContext = "patient";

    // ── Decision ──────────────────────────────────────────────────────────

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ConsentStatus status = ConsentStatus.draft;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "provision_type", nullable = false, length = 10)
    private ProvisionType provisionType = ProvisionType.permit;

    // ── Scope & resources ─────────────────────────────────────────────────

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "consent_resource_class",
                     joinColumns = @JoinColumn(name = "consent_record_id"))
    @Column(name = "resource_class", length = 64)
    @BatchSize(size = 50)  // N+1 prevention: loads all resourceClasses in one IN query
    private List<String> resourceClasses = new ArrayList<>();

    /**
     * Permitted FHIR operations for this consent, as SMART v2.2 operation letters.
     *
     * <p>Letter mapping:
     * <ul>
     *   <li>{@code r} — read   (HTTP GET /{id})
     *   <li>{@code s} — search (HTTP GET /{type}?...)
     *   <li>{@code c} — create (HTTP POST)
     *   <li>{@code u} — update (HTTP PUT or PATCH)
     *   <li>{@code d} — delete (HTTP DELETE)
     * </ul>
     *
     * <p>Examples: {@code "rs"} = read+search only · {@code "cruds"} = full access.
     * Empty string = wildcard (all operations — backward-compatible with pre-v1.0 records).
     *
     * <p>Derived automatically from {@link #scopeValues} via
     * {@link #derivePermittedOperationsFromScopes()} whenever scopeValues is set.
     */
    @Column(name = "permitted_operations", length = 10)
    private String permittedOperations = "";

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "consent_scope",
                     joinColumns = @JoinColumn(name = "consent_record_id"))
    @Column(name = "scope_value", length = 128)
    @BatchSize(size = 50)  // N+1 prevention: loads all scopeValues in one IN query
    private List<String> scopeValues = new ArrayList<>();

    // ── Period ────────────────────────────────────────────────────────────

    @Column(name = "period_start")
    private LocalDate periodStart;

    @Column(name = "period_end")
    private LocalDate periodEnd;

    // ── Regulatory ────────────────────────────────────────────────────────

    @Column(name = "regulatory_basis", length = 128)
    private String regulatoryBasis;

    @Column(name = "organisation_id", length = 128)
    private String organisationId;

    // ── Audit ─────────────────────────────────────────────────────────────

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "note", length = 1024)
    private String note;

    // ── Enums ─────────────────────────────────────────────────────────────

    public enum ConsentStatus {
        draft, proposed, active, rejected, inactive, entered_in_error
    }

    public enum ProvisionType {
        permit, deny
    }

    /**
     * FHIR/SMART operation types, distinct from raw HTTP method.
     * Passed by the interceptor after it inspects {@code RequestDetails.getRestOperationType()}.
     */
    public enum FhirOperation {
        /** HTTP GET /{ResourceType}/{id} or /{ResourceType}/{id}/_history */
        READ,
        /** HTTP GET /{ResourceType}?... or POST /{ResourceType}/_search */
        SEARCH,
        /** HTTP POST /{ResourceType} */
        CREATE,
        /** HTTP PUT /{ResourceType}/{id} or HTTP PATCH */
        UPDATE,
        /** HTTP DELETE /{ResourceType}/{id} */
        DELETE,
        /** Any other operation — allowed by default */
        OTHER
    }

    // ── Business methods ──────────────────────────────────────────────────

    /**
     * Returns true if this consent is currently valid:
     * status is {@code active} and today (UTC) is within the period (if set).
     *
     * <p>Uses UTC explicitly — using the JVM default timezone would make consent
     * expiry non-deterministic across deployments in different time zones and could
     * allow a consent to appear expired hours before or after its {@code periodEnd}
     * date depending on server location. Healthcare consent expiry is legally
     * significant; UTC is the correct reference.
     */
    public boolean isEffective() {
        if (status != ConsentStatus.active) return false;
        LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
        if (periodStart != null && today.isBefore(periodStart)) return false;
        if (periodEnd   != null && today.isAfter(periodEnd))    return false;
        return true;
    }

    /**
     * Returns true if this consent covers the given FHIR resource type.
     * An empty {@link #resourceClasses} list means all resource types (wildcard).
     */
    public boolean coversResource(String resourceType) {
        return resourceClasses.isEmpty()
            || resourceClasses.stream().anyMatch(rc -> rc.equalsIgnoreCase(resourceType));
    }

    /**
     * Returns true if this consent permits the given FHIR operation.
     *
     * <p>Uses the precise {@link FhirOperation} enum to distinguish between
     * read ({@code r}) and search ({@code s}), which both use HTTP GET but
     * are separate SMART v2.2 scope letters.
     *
     * <p>If {@link #permittedOperations} is empty or null, all operations
     * are permitted (wildcard — backward-compatible with pre-v1.0.0 records).
     */
    public boolean coversOperation(FhirOperation operation) {
        if (permittedOperations == null || permittedOperations.isBlank()) {
            return true; // wildcard
        }
        char required = toOperationLetter(operation);
        return required == 0 || permittedOperations.indexOf(required) >= 0;
    }

    /**
     * Derives {@link #permittedOperations} from {@link #scopeValues}.
     *
     * <p>Handles both SMART v1 and SMART v2.2 scope formats:
     *
     * <p><b>SMART v2.2 (letter-based):</b> {@code patient/{resource}.{ops}} where ops is a
     * combination of letters {@code r,s,c,u,d}.
     *
     * <p><b>SMART v1 (word-based):</b> {@code patient/{resource}.read} or
     * {@code patient/{resource}.write}. Mapped as:
     * <ul>
     *   <li>{@code .read}  → {@code "rs"} (read + search — both are HTTP GET)
     *   <li>{@code .write} → {@code "cud"} (create, update, delete)
     *   <li>{@code .*}     → {@code ""} (wildcard — all operations)
     * </ul>
     *
     * <p>Non-FHIR scopes ({@code launch}, {@code openid}, {@code fhirUser},
     * {@code launch/patient}) contain no dot separator and are intentionally
     * ignored — they do not represent resource-level operations.
     *
     * <p>Examples:
     * <ul>
     *   <li>{@code ["patient/Observation.rs"]}   → {@code "rs"}
     *   <li>{@code ["patient/Observation.read"]} → {@code "rs"} (SMART v1)
     *   <li>{@code ["patient/Observation.write"]}→ {@code "cud"} (SMART v1)
     *   <li>{@code ["patient/Observation.cruds"]}→ {@code "cruds"}
     *   <li>{@code ["patient/*.rs", "patient/Condition.c"]} → {@code "rsc"}
     *   <li>{@code ["patient/Observation.*"]}    → {@code ""} (wildcard)
     *   <li>{@code ["openid", "launch"]}         → {@code ""} (wildcard — non-FHIR scopes)
     *   <li>{@code []}                           → {@code ""} (wildcard — no scopes means no restriction)
     * </ul>
     */
    public void derivePermittedOperationsFromScopes() {
        if (scopeValues == null || scopeValues.isEmpty()) {
            this.permittedOperations = "";
            return;
        }
        Set<Character> ops = new LinkedHashSet<>();

        for (String scope : scopeValues) {
            int dot = scope.lastIndexOf('.');
            // Scopes without a dot (openid, launch, fhirUser, launch/patient)
            // are not FHIR resource scopes — they carry no operation letters.
            // Intentionally skipped: they do not restrict FHIR resource access.
            if (dot < 0 || dot == scope.length() - 1) continue;

            String suffix = scope.substring(dot + 1);

            // SMART v1 word-based suffixes — map to equivalent v2 letter sets
            if ("read".equals(suffix)) {
                ops.add('r');
                ops.add('s');
                continue;
            }
            if ("write".equals(suffix)) {
                ops.add('c');
                ops.add('u');
                ops.add('d');
                continue;
            }
            if ("*".equals(suffix)) {
                // Wildcard suffix overrides all other scopes, including any
                // operation letters already added to ops in earlier iterations.
                // The early return discards the partially-built ops set — correct:
                // wildcard means no operation restriction. Scope order is irrelevant.
                this.permittedOperations = "";
                return;
            }

            for (char c : suffix.toCharArray()) {
                if ("rscud".indexOf(c) >= 0) {
                    ops.add(c);
                }
            }
        }

        // OBS-1: Stream reduction order here is insertion order (LinkedHashSet).
        // Example: ["patient/Observation.rs"] produces "rs", not "sr".
        // The ORDER of letters in permittedOperations is COSMETIC — coversOperation()
        // uses indexOf() which is order-independent. Do not change LinkedHashSet to
        // a sorted structure to "normalise" the string — it has no functional effect
        // and would only add complexity.
        this.permittedOperations = ops.stream()
            .map(String::valueOf)
            .reduce("", String::concat);
    }

    // ── Private helpers ───────────────────────────────────────────────────

    /**
     * OBS-A: Maps FhirOperation enum to its single-char code in {@link #permittedOperations}.
     *
     * <p>The mapping is:
     * <pre>
     *   r — READ   (HTTP GET /{Resource}/{id})
     *   s — SEARCH (HTTP GET /{Resource}?...)
     *   c — CREATE (HTTP POST /{Resource})
     *   u — UPDATE (HTTP PUT /{Resource}/{id})
     *   d — DELETE (HTTP DELETE /{Resource}/{id})
     *   0 — OTHER  (any unrecognised op — returns 0 meaning "permitted by default")
     * </pre>
     *
     * <p>These single-character codes are permanently committed to the database
     * in the {@code permitted_operations} VARCHAR column. Never reuse a letter
     * for a different operation type — it would silently grant or deny access
     * to existing records. If a new operation type is added, use a new letter
     * that is not currently in use (e.g. 'e' for EXECUTE/$operation).
     */
    private char toOperationLetter(FhirOperation op) {
        return switch (op) {
            case READ   -> 'r';
            case SEARCH -> 's';
            case CREATE -> 'c';
            case UPDATE -> 'u';
            case DELETE -> 'd';
            case OTHER  -> 0;   // unknown — allow
        };
    }

    // ── Getters / setters ─────────────────────────────────────────────────

    public Long getId()                              { return id; }
    public String getFhirConsentId()                 { return fhirConsentId; }
    public void   setFhirConsentId(String v)         { fhirConsentId = v; }
    public String getPatientId()                     { return patientId; }
    public void   setPatientId(String v)             { patientId = v; }
    public String getActorReference()                { return actorReference; }
    public void   setActorReference(String v)        { actorReference = v; }
    public String getScopeContext()                  { return scopeContext; }
    public void   setScopeContext(String v) {
        // OBS-6 FIX: fail fast with a clear message before the DB constraint rejects it.
        // Previously an invalid value like "xyz" passed through the setter and only
        // failed at repo.save() with a cryptic ConstraintViolationException from PostgreSQL.
        if (v != null && !v.equals("patient") && !v.equals("user") && !v.equals("system")) {
            throw new IllegalArgumentException(
                "scopeContext must be 'patient', 'user', or 'system'. Got: '" + v + "'");
        }
        scopeContext = v != null ? v : "patient";
    }
    public ConsentStatus getStatus()                 { return status; }
    public void   setStatus(ConsentStatus v)         { status = v; }
    public ProvisionType getProvisionType()          { return provisionType; }
    public void   setProvisionType(ProvisionType v)  { provisionType = v; }
    public List<String> getResourceClasses()         { return resourceClasses; }
    public void   setResourceClasses(List<String> v) { resourceClasses = v; }
    public String getPermittedOperations()           { return permittedOperations; }
    public void   setPermittedOperations(String v)   { permittedOperations = v; }
    public List<String> getScopeValues()             { return scopeValues; }
    public void setScopeValues(List<String> v) {
        scopeValues = v;
        derivePermittedOperationsFromScopes();
    }
    public LocalDate getPeriodStart()                { return periodStart; }
    public void   setPeriodStart(LocalDate v)        { periodStart = v; }
    public LocalDate getPeriodEnd()                  { return periodEnd; }
    public void   setPeriodEnd(LocalDate v)          { periodEnd = v; }
    public String getRegulatoryBasis()               { return regulatoryBasis; }
    public void   setRegulatoryBasis(String v)       { regulatoryBasis = v; }
    public String getOrganisationId()                { return organisationId; }
    public void   setOrganisationId(String v)        { organisationId = v; }
    public Instant getCreatedAt()                    { return createdAt; }
    public Instant getUpdatedAt()                    { return updatedAt; }
    public String getNote()                          { return note; }
    public void   setNote(String v)                  { note = v; }
}
