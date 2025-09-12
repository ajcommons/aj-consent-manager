# Installation Guide — AJ FHIR Consent Manager

This guide covers every supported installation path from a quick Docker
two-liner through to a production Kubernetes deployment.

---

## Prerequisites

| Requirement | Minimum version | Notes |
|---|---|---|
| Java | 21 | OpenJDK or Eclipse Temurin |
| Maven | 3.9 | Build only — not needed for Docker |
| PostgreSQL | 15 | Hosted or Docker |
| Docker | 24 | Optional — simplest path |
| Docker Compose | 2.20 | Optional |

---

## Option A — Docker Compose (recommended for first run)

The fastest path. No Java or Maven installation required.

```bash
git clone https://github.com/AKHester-Technologies/ajfhir-consent-manager.git
cd ajfhir-consent-manager
cp .env.example .env
```

Edit `.env` with your values (see required variables below), then:

```bash
docker-compose up -d
```

Verify it started:

```bash
curl http://localhost:8082/actuator/health
# Expected: {"status":"UP"}
```

The consent manager listens on port `8082` by default.

---

## Option B — Docker Compose dev stack (with HAPI FHIR + Keycloak)

Starts the full local stack: HAPI FHIR JPA, Keycloak (auth server),
PostgreSQL, and the Consent Manager — everything needed to test enforcement
end-to-end without any external services.

```bash
docker-compose -f docker-compose.dev.yml up -d
```

Services and ports:

| Service | Port | URL |
|---|---|---|
| Consent Manager | 8082 | http://localhost:8082 |
| HAPI FHIR JPA | 8080 | http://localhost:8080/fhir |
| Keycloak | 9000 | http://localhost:9000 |
| PostgreSQL | 5432 | localhost:5432 |

All four services expose health checks. Wait until all show `healthy`:

```bash
docker-compose -f docker-compose.dev.yml ps
```

---

## Option C — Build from source

```bash
git clone https://github.com/AKHester-Technologies/ajfhir-consent-manager.git
cd ajfhir-consent-manager

# Run tests
mvn test

# Build fat JAR
mvn package -DskipTests

# Run
java -jar target/ajfhir-consent-manager-*.jar
```

Environment variables must be set before starting — see Configuration section.

---

## Option D — Kubernetes / Helm

The Consent Manager is stateless (PostgreSQL holds all state). Any
Kubernetes deployment works. Minimum recommended manifest:

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ajfhir-consent-manager
spec:
  replicas: 2
  selector:
    matchLabels:
      app: ajfhir-consent-manager
  template:
    metadata:
      labels:
        app: ajfhir-consent-manager
    spec:
      containers:
        - name: consent-manager
          image: ajfhir/consent-manager:1.0.2
          ports:
            - containerPort: 8082
          env:
            - name: DB_PASS
              valueFrom:
                secretKeyRef:
                  name: ajfhir-secrets
                  key: db-password
            - name: CONSENT_JWKS_URI
              value: "https://your-auth-server/oauth2/jwks"
            - name: JWT_EXPECTED_ISSUER
              value: "https://your-auth-server"
            - name: FHIR_BASE_URL
              value: "https://your-hapi-fhir/fhir"
          livenessProbe:
            httpGet:
              path: /actuator/health
              port: 8082
            initialDelaySeconds: 30
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: 8082
            initialDelaySeconds: 15
```

**Secret management:** Never put `DB_PASS` or `FHIR_SERVICE_TOKEN` in
a ConfigMap. Use Kubernetes Secrets, AWS Secrets Manager, Azure Key Vault,
or HashiCorp Vault.

---

## Required environment variables

These three variables have no default. The application will fail to start
or behave incorrectly without them.

```
DB_PASS=<strong-random-password>
CONSENT_JWKS_URI=https://your-auth-server/oauth2/jwks
JWT_EXPECTED_ISSUER=https://your-auth-server
```

Generate a strong DB password:

```bash
openssl rand -hex 32
```

---

## Database initialisation

Flyway runs automatically on first startup and creates all tables.
No manual SQL execution is required.

```
V1__initial_consent_schema.sql   — core tables
V2__user_context_and_scope_context.sql — scope_context column
V3__sandbox_seed_data.sql        — test data (excluded in production)
```

To verify migrations ran:

```bash
docker exec <db-container> psql -U ajfhir -d ajfhir_consent \
  -c "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;"
```

---

## Connecting to your HAPI FHIR server

The Consent Manager runs **alongside** your HAPI FHIR server, not instead
of it. Your HAPI FHIR server must register the two interceptors:

```java
// In your HAPI FHIR server configuration:
@Autowired ConsentEnforcementInterceptor consentEnforcement;
@Autowired ConsentFhirWriteInterceptor   consentFhirWrite;

@Bean
public RestfulServer fhirServer() {
    RestfulServer server = new RestfulServer(fhirContext);
    server.registerInterceptor(consentEnforcement);
    server.registerInterceptor(consentFhirWrite);
    return server;
}
```

The Consent Manager and HAPI FHIR must share the same PostgreSQL instance
(or the CM must be able to reach the HAPI FHIR REST API for sync).

---

## Verifying the installation

```bash
# 1. Health check
curl http://localhost:8082/actuator/health

# 2. FHIR metadata (no auth required)
curl http://localhost:8082/fhir/metadata

# 3. Confirm deny-by-default is active
# Any FHIR request without a valid Bearer token should return 403
curl http://localhost:8082/fhir/Patient/test
# Expected: 403 Forbidden

# 4. Check database tables exist
docker exec <db> psql -U ajfhir -d ajfhir_consent \
  -c "\dt"
# Expected: consent_record, consent_audit_event, consent_resource_class, consent_scope
```

---

## Uninstalling

```bash
# Stop and remove containers + volumes
docker-compose down -v

# Drop the database (if self-managed PostgreSQL)
psql -U postgres -c "DROP DATABASE ajfhir_consent;"
```
