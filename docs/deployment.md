<!--
  AJ FHIR Consent Manager — Community Edition
  Copyright 2026 AKHester Technologies (ajfhir.org)
  LGPL v3.0 — https://www.gnu.org/licenses/lgpl-3.0.html
-->

# Deployment Guide — AJ FHIR Consent Manager

Production-grade deployment covering nginx, TLS, secrets management,
database hardening, high availability, logging, and monitoring.

---

## Deployment architecture

```
Internet
    │
    ▼
Reverse proxy (nginx / Traefik / AWS ALB)
    │  TLS termination — HTTPS :443
    │  Rate limiting
    │  X-Forwarded-For header forwarded
    │  Actuator blocked from external access
    ▼
AJ FHIR Consent Manager  :8082  (internal only)
    │  Consent enforcement interceptor
    │  REST API  /api/consent/**
    │  Patient portal  /consent/portal/**
    │
    ├── PostgreSQL :5432  (private subnet)
    │
    └── HAPI FHIR JPA :8080  (internal only)
            └── PostgreSQL :5433 or same instance, different DB
```

The Consent Manager **must** sit between the internet and HAPI FHIR.
HAPI FHIR must not be directly accessible from outside — all FHIR traffic
must pass through the Consent Manager interceptor.

---

## nginx configuration

Minimum production nginx configuration:

```nginx
server {
    listen 443 ssl http2;
    server_name consent.your-domain.com;

    ssl_certificate     /etc/letsencrypt/live/consent.your-domain.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/consent.your-domain.com/privkey.pem;
    ssl_protocols       TLSv1.2 TLSv1.3;
    ssl_ciphers         HIGH:!aNULL:!MD5;

    # Forward real client IP for IHE ATNA audit trail
    proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header Host              $host;

    # FHIR API + patient portal
    location / {
        proxy_pass http://localhost:8082;
        proxy_read_timeout 60s;
    }

    # Block actuator from external access
    # Prometheus scraping should happen inside the private network
    location /actuator {
        deny all;
        return 403;
    }

    # Rate limiting — adjust limits for your traffic
    limit_req_zone $binary_remote_addr zone=consent_api:10m rate=60r/m;
    location /api/ {
        limit_req zone=consent_api burst=20 nodelay;
        proxy_pass http://localhost:8082;
    }
}

# Redirect HTTP to HTTPS
server {
    listen 80;
    server_name consent.your-domain.com;
    return 301 https://$server_name$request_uri;
}
```

---

## TLS certificate (Let's Encrypt)

```bash
# Install certbot
apt install certbot python3-certbot-nginx

# Obtain certificate
certbot --nginx -d consent.your-domain.com

# Auto-renewal (cron)
echo "0 3 * * * certbot renew --quiet" | crontab -
```

---

## Environment variables and secrets management

Never put secrets in Docker Compose files or environment variable files
that are committed to version control.

### Docker Swarm / Kubernetes secrets

```bash
# Kubernetes Secret
kubectl create secret generic ajfhir-secrets \
  --from-literal=db-password=$(openssl rand -hex 32) \
  --from-literal=fhir-service-token=<your-service-token>
```

Reference in your Deployment:

```yaml
env:
  - name: DB_PASS
    valueFrom:
      secretKeyRef:
        name: ajfhir-secrets
        key: db-password
  - name: FHIR_SERVICE_TOKEN
    valueFrom:
      secretKeyRef:
        name: ajfhir-secrets
        key: fhir-service-token
```

### AWS Secrets Manager

```bash
# Store secrets
aws secretsmanager create-secret \
  --name ajfhir/consent-manager \
  --secret-string '{"DB_PASS":"'$(openssl rand -hex 32)'"}'

# Retrieve at runtime (via AWS SDK or ECS task role)
```

### HashiCorp Vault

```bash
vault kv put secret/ajfhir/consent-manager \
  DB_PASS=$(openssl rand -hex 32) \
  FHIR_SERVICE_TOKEN=<token>
```

---

## PostgreSQL hardening

### Create a dedicated database user

```sql
-- Run as postgres superuser
CREATE USER ajfhir WITH PASSWORD '<strong-random-password>';
CREATE DATABASE ajfhir_consent OWNER ajfhir;

-- Limit privileges — ajfhir only needs DML, not DDL (Flyway handles DDL)
-- Flyway itself needs CREATE TABLE, so it runs with a migration user or superuser
-- and the application user only has DML after migrations complete.
GRANT CONNECT ON DATABASE ajfhir_consent TO ajfhir;
GRANT USAGE ON SCHEMA public TO ajfhir;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO ajfhir;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO ajfhir;
```

### Enable TLS for PostgreSQL connections

```bash
# In DB_URL:
DB_URL=jdbc:postgresql://your-db-host:5432/ajfhir_consent?sslmode=require
```

### Recommended PostgreSQL settings

```
# postgresql.conf
ssl = on
log_connections = on
log_disconnections = on
log_min_duration_statement = 2000   # log slow queries > 2s
```

---

## High availability

The Consent Manager is **stateless** — all state is in PostgreSQL.
Multiple instances can run behind a load balancer.

### Session sharing for the patient portal

The patient portal uses server-side sessions. In a multi-instance deployment,
sessions must be shared. Add Spring Session JDBC:

```yaml
# application.yml
spring:
  session:
    store-type: jdbc
    jdbc:
      initialize-schema: always
      table-name: SPRING_SESSION
```

```sql
-- Spring Session tables are auto-created with initialize-schema: always
-- Or apply manually from the Spring Session JDBC schema:
-- https://github.com/spring-projects/spring-session/blob/main/spring-session-jdbc/src/main/resources/org/springframework/session/jdbc/schema-postgresql.sql
```

### Kubernetes deployment example

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ajfhir-consent-manager
  namespace: health
spec:
  replicas: 3
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxUnavailable: 1
      maxSurge: 1
  selector:
    matchLabels:
      app: ajfhir-consent-manager
  template:
    metadata:
      labels:
        app: ajfhir-consent-manager
      annotations:
        prometheus.io/scrape: "true"
        prometheus.io/port:   "8082"
        prometheus.io/path:   "/actuator/prometheus"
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
            - name: FHIR_SERVICE_TOKEN
              valueFrom:
                secretKeyRef:
                  name: ajfhir-secrets
                  key: fhir-service-token
          livenessProbe:
            httpGet:
              path: /actuator/health
              port: 8082
            initialDelaySeconds: 45
            periodSeconds: 30
          readinessProbe:
            httpGet:
              path: /actuator/health
              port: 8082
            initialDelaySeconds: 20
            periodSeconds: 10
          resources:
            requests:
              cpu:    250m
              memory: 512Mi
            limits:
              cpu:    1000m
              memory: 1Gi
---
apiVersion: v1
kind: Service
metadata:
  name: ajfhir-consent-manager
  namespace: health
spec:
  selector:
    app: ajfhir-consent-manager
  ports:
    - port: 8082
      targetPort: 8082
```

---

## Logging

The Consent Manager uses SLF4J with Logback. Default log level is `INFO`.

### Log levels to configure for production

```yaml
# application.yml
logging:
  level:
    com.ajfhir.consent: INFO
    org.springframework.security: WARN   # reduce JWT validation noise
    ca.uhn.fhir: WARN                    # reduce HAPI noise
    org.hibernate.SQL: WARN              # set to DEBUG for query debugging
```

### Structured JSON logging (for log aggregators)

Add Logstash logback encoder to `pom.xml`:

```xml
<dependency>
  <groupId>net.logstash.logback</groupId>
  <artifactId>logstash-logback-encoder</artifactId>
  <version>7.4</version>
</dependency>
```

Then configure `logback.xml` in `src/main/resources`:

```xml
<appender name="JSON" class="ch.qos.logback.core.ConsoleAppender">
  <encoder class="net.logstash.logback.encoder.LogstashEncoder"/>
</appender>
<root level="INFO">
  <appender-ref ref="JSON"/>
</root>
```

### Key log patterns to monitor

| Log message | Level | Meaning |
|---|---|---|
| `Consent DENY` | DEBUG | Normal deny — check if unexpected denies are occurring |
| `BREAK-GLASS ATTEMPT` | WARN | Emergency access attempted — requires compliance review |
| `Consent async task rejected` | ERROR | Audit queue full — increase `maxPoolSize` or reduce load |
| `JWT issuer NOT validated` | WARN | `JWT_EXPECTED_ISSUER` not set — **fix before production** |
| `Webhook URL uses plain HTTP` | WARN | Webhook not encrypted |
| `Token validation failed` | WARN | Invalid JWT — may indicate token substitution attempts |

---

## Monitoring

### Prometheus metrics

The actuator exposes Prometheus metrics at `/actuator/prometheus`.
This endpoint should be accessible only within your private network —
block it at the reverse proxy for external traffic.

Key metrics:

| Metric | Description |
|---|---|
| `http_server_requests_seconds` | Request latency by endpoint |
| `jvm_memory_used_bytes` | JVM heap usage |
| `hikaricp_connections_active` | Active DB connections |
| `executor_active_threads{name="consentAsyncExecutor"}` | Async audit thread pool |
| `executor_queued_tasks{name="consentAsyncExecutor"}` | Audit queue depth — alert if > 150 |

### Grafana dashboard

Import the community dashboard JSON from `docs/grafana-dashboard.json`
(included in the release ZIP) or create alerts on:

- Audit queue depth > 150 (approaching 200 capacity limit)
- HTTP 403 rate spike (potential consent bypass attempt)
- `break-glass-attempt` audit events (query `consent_audit_event` table)
- PostgreSQL connection pool exhaustion

### Health check endpoint

```bash
curl http://localhost:8082/actuator/health
# Returns: {"status":"UP"}
# Returns: {"status":"DOWN","components":{"db":{"status":"DOWN"}}} on DB failure
```

The health endpoint is intentionally public (for load balancer health checks).

---

## Data retention and backup

### Consent record backup

```bash
# Daily backup
pg_dump -U ajfhir -d ajfhir_consent \
  --table=consent_record \
  --table=consent_audit_event \
  --table=consent_resource_class \
  --table=consent_scope \
  > ajfhir_consent_$(date +%Y%m%d).sql
```

### Retention policy

Deploying organisations must set retention periods per applicable law:

```sql
-- Delete inactive consents older than 7 years (example for HIPAA)
DELETE FROM consent_record
WHERE status = 'inactive'
  AND updated_at < NOW() - INTERVAL '7 years';

-- Delete audit events older than 7 years
DELETE FROM consent_audit_event
WHERE recorded_at < NOW() - INTERVAL '7 years';
```

Run these as a scheduled job (cron, pg_cron, or Kubernetes CronJob).

### Right-to-erasure (GDPR Art.17, PDPA, DISHA)

```sql
-- Erase all data for a specific patient
BEGIN;
DELETE FROM consent_audit_event WHERE patient_id = 'Patient/<id>';
DELETE FROM consent_record        WHERE patient_id = 'Patient/<id>';
COMMIT;
```

---

## Upgrading

```bash
# 1. Back up the database
pg_dump -U ajfhir ajfhir_consent > backup_$(date +%Y%m%d).sql

# 2. Pull the new image
docker pull ajfhir/consent-manager:1.0.2

# 3. Flyway runs new migrations automatically on startup
docker-compose up -d

# 4. Verify health
curl http://localhost:8082/actuator/health

# 5. Check Flyway migration history
docker exec <db> psql -U ajfhir -d ajfhir_consent \
  -c "SELECT * FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 5;"
```

Flyway migrations are always additive and backward-compatible.
No downtime is required for minor version upgrades.
