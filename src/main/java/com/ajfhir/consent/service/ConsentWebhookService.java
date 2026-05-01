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
package com.ajfhir.consent.service;

import com.ajfhir.consent.config.ConsentManagerProperties;
import com.ajfhir.consent.model.ConsentRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;

/**
 * CE Feature 6 — Outbound consent decision webhook.
 *
 * <p>Fires an HTTP POST to each configured endpoint after a consent is
 * created, updated, revoked, or a permit/deny decision is made. This lets
 * developers integrate consent events into their own application flow
 * (e.g. invalidate a session cache on revocation, trigger a UI notification
 * on grant) without polling the REST API.
 *
 * <p>All calls are {@code @Async} — they never block the request path.
 * Failures are logged but never propagate; the webhook is best-effort.
 *
 * <h3>Configuration</h3>
 * <pre>
 * consent-manager:
 *   webhook-urls:
 *     - https://myapp.example.com/hooks/consent
 *     - https://monitoring.example.com/consent-events
 *   webhook-timeout-seconds: 5    # default
 * </pre>
 *
 * <h3>Payload (JSON)</h3>
 * <pre>
 * {
 *   "event":       "consent.created" | "consent.updated" | "consent.revoked" | "consent.decision",
 *   "consentId":   123,
 *   "patientId":   "Patient/patient-123",
 *   "actorRef":    "Device/my-smart-app",
 *   "provision":   "permit" | "deny",
 *   "status":      "active" | "inactive",
 *   "resources":   ["Observation", "Patient"],
 *   "timestamp":   "2025-06-03T10:15:30Z"
 * }
 * </pre>
 */
@Service
public class ConsentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(ConsentWebhookService.class);

    private final ConsentManagerProperties props;
    private final HttpClient               httpClient;

    public ConsentWebhookService(ConsentManagerProperties props) {
        this.props = props;
        this.httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    }

    /**
     * SEC-W1 FIX: Validate webhook URLs at startup to prevent SSRF via misconfiguration.
     *
     * Rejects non-http/https schemes (file://, ftp://, etc.).
     * Warns on plain HTTP (unencrypted) and loopback/link-local addresses.
     * An invalid URI causes startup failure so operators are forced to fix it
     * before the application accepts traffic.
     */
    @PostConstruct
    void validateWebhookUrls() {
        List<String> urls = props.getWebhookUrls();
        if (urls == null || urls.isEmpty()) return;
        for (String url : urls) {
            try {
                URI uri = URI.create(url);
                String scheme = uri.getScheme();
                String host   = uri.getHost();
                if (!"https".equals(scheme) && !"http".equals(scheme)) {
                    throw new IllegalStateException(
                        "Webhook URL must use http or https scheme. Got: " + url +
                        " — file://, ftp://, and other schemes are not permitted " +
                        "(SSRF prevention).");
                }
                if ("http".equals(scheme)) {
                    // SEC-2 FIX: URL not logged — may contain embedded API keys
                    log.warn("SEC: A configured webhook URL uses plain HTTP — " +
                        "consent events will be transmitted unencrypted. " +
                        "Update to HTTPS in production. (URL omitted from log)");
                }
                if (host == null) {
                    throw new IllegalStateException("Webhook URL has no host: " + url);
                }
                if (host.equals("169.254.169.254") || host.startsWith("169.254.") ||
                    host.equals("localhost") || host.equals("127.0.0.1") ||
                    host.equals("::1") || host.equals("0.0.0.0")) {
                    // SEC-2 FIX: URL not logged — may contain embedded API keys
                    log.warn("SEC: A configured webhook URL points to a loopback/" +
                        "link-local address. Verify this is intentional " +
                        "(possible SSRF risk). URL omitted from log.");
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalStateException(
                    "Invalid webhook URL in consent-manager.webhook-urls: " + url, ex);
            }
        }
        log.info("Webhook URL validation passed — {} URL(s) configured", urls.size());
    }

    @Async("consentAsyncExecutor")
    public void fireCreated(ConsentRecord record) {
        fire("consent.created", record);
    }

    @Async("consentAsyncExecutor")
    public void fireUpdated(ConsentRecord record) {
        fire("consent.updated", record);
    }

    @Async("consentAsyncExecutor")
    public void fireRevoked(ConsentRecord record) {
        fire("consent.revoked", record);
    }

    // ── Private ────────────────────────────────────────────────────────────

    private void fire(String event, ConsentRecord record) {
        List<String> urls = props.getWebhookUrls();
        if (urls == null || urls.isEmpty()) return;

        String payload = buildPayload(event, record);
        int timeoutSec = props.getWebhookTimeoutSeconds() > 0
            ? props.getWebhookTimeoutSeconds() : 5;

        for (String url : urls) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("X-Consent-Event", event)
                    .timeout(Duration.ofSeconds(timeoutSec))
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

                // DESIGN-4 FIX (applied): replaced blocking send() with sendAsync().
                // httpClient.send() blocked the consentAsyncExecutor thread for the
                // full HTTP round-trip. With 4+ webhook URLs, all 16 executor threads
                // could be occupied on HTTP I/O, starving FHIR audit and sync.
                // sendAsync() hands the I/O to the JDK's selector thread immediately,
                // releasing the executor thread for other work.
                httpClient.sendAsync(req, java.net.http.HttpResponse.BodyHandlers.ofString())
                    .thenAccept(resp -> {
                        if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                            log.debug("Webhook delivered — event={}, status={}",
                                event, resp.statusCode());
                        } else {
                            // Finding 4 FIX (SEC-2 regression): URL not logged.
                            // Webhook URLs may contain embedded API keys/tokens.
                            // SEC-2 fixed startup logs; these delivery-failure callbacks
                            // still logged the URL at WARN on every HTTP error.
                            log.warn("Webhook non-2xx — event={}, status={} (URL redacted)",
                                event, resp.statusCode());
                        }
                    })
                    .exceptionally(ex -> {
                        // URL redacted — may contain embedded credentials (SEC-2)
                        log.warn("Webhook delivery failed — event={}: {} (URL redacted)",
                            event, ex.getMessage());
                        return null;
                    });
            } catch (Exception ex) {
                // URI.create() or request build failed — log and continue
                // URL redacted for consistency with SEC-2 fix (line ~115 onward)
                log.warn("Webhook request build failed — event={}: {} (URL redacted)",
                    event, ex.getMessage());
            }
        }
    }

    private String buildPayload(String event, ConsentRecord record) {
        // Build JSON manually — no Jackson dependency on this class.
        // All string values are passed through jsonEscape() to prevent
        // special characters (quotes, backslashes, control chars) breaking
        // the JSON payload — e.g. a patientId containing a quote would
        // produce invalid JSON with naive string concatenation.
        String resources = record.getResourceClasses().isEmpty()
            ? "[]"
            : "[" + record.getResourceClasses().stream()
                .map(r -> "\"" + jsonEscape(r) + "\"")
                .reduce((a, b) -> a + "," + b).orElse("") + "]";

        return String.format("""
            {
              "event":     "%s",
              "consentId": %d,
              "patientId": "%s",
              "actorRef":  "%s",
              "provision": "%s",
              "status":    "%s",
              "resources": %s,
              "timestamp": "%s"
            }""",
            jsonEscape(event),
            record.getId() != null ? record.getId() : 0,
            // OBS-B FIX: patientId only included when webhookIncludePatientId=true.
            // patientId is PHI — sending to third-party endpoints requires BAA.
            // Default: false — the consentId is sufficient for lookups.
            props.isWebhookIncludePatientId()
                ? jsonEscape(nvl(record.getPatientId()))
                : "[redacted]",
            jsonEscape(nvl(record.getActorReference())),
            jsonEscape(record.getProvisionType() != null ? record.getProvisionType().name() : "unknown"),
            jsonEscape(record.getStatus() != null ? record.getStatus().name() : "unknown"),
            resources,
            java.time.Instant.now().toString()
        );
    }

    /** Escapes a string for safe embedding in a JSON value. */
    private static String jsonEscape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String nvl(String s) {
        return s != null ? s : "";
    }
}
