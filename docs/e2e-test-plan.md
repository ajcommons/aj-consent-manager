# Portal End-to-End Test Plan
## AJ FHIR Consent Manager — Patient Portal

**Status:** Plan only — implementation deferred to QA sprint  
**Copyright:** 2026 AJCommons.org  
**Target framework:** Playwright (Java) — recommended over Selenium for Spring Boot

---

## Why Playwright over Selenium

Playwright is preferred for this codebase for three specific reasons:

1. **Built-in network interception** — the portal OIDC login flow redirects to an external auth
   server. Playwright can intercept and stub those redirects without a real auth server running.
   Selenium requires a running OIDC provider or a proxy layer.

2. **Auto-waiting** — Thymeleaf forms redirect after POST; Playwright waits for navigation
   automatically. Selenium requires explicit `WebDriverWait` boilerplate on every redirect.

3. **`@SpringBootTest` + Playwright** — Spring Boot 3.3 supports `@SpringBootTest(webEnvironment
   = RANDOM_PORT)` which starts the full server. Playwright connects to `localhost:{randomPort}`.
   No Selenium Grid, no ChromeDriver management.

---

## Test environment setup

### Dependencies to add to `pom.xml` (test scope)

```xml
<!-- Playwright for Java -->
<dependency>
  <groupId>com.microsoft.playwright</groupId>
  <artifactId>playwright</artifactId>
  <version>1.44.0</version>
  <scope>test</scope>
</dependency>

<!-- WireMock for OIDC stub -->
<dependency>
  <groupId>org.wiremock</groupId>
  <artifactId>wiremock-standalone</artifactId>
  <version>3.5.4</version>
  <scope>test</scope>
</dependency>
```

### Base class pattern

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
abstract class PortalE2EBase {

    @LocalServerPort int port;
    static Playwright playwright;
    static Browser browser;
    Page page;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch(
            new BrowserType.LaunchOptions().setHeadless(true));
    }

    @AfterAll
    static void closeBrowser() {
        browser.close();
        playwright.close();
    }

    @BeforeEach
    void newPage() {
        page = browser.newPage();
    }

    @AfterEach
    void closePage() {
        page.close();
    }

    String baseUrl() {
        return "http://localhost:" + port + "/consent/portal";
    }
}
```

### OIDC stub (WireMock)

The portal uses OIDC login at `/oauth2/authorization/smart-auth-server`. In E2E tests,
replace the real auth server with a WireMock stub that:
1. Returns a redirect to the portal callback with a pre-built code
2. Exchanges the code for a JWT with the correct `sub`, `name`, and `patient` claims
3. The JWT is signed with a test RSA key registered in `application-test.yml`

```java
@WireMockTest(httpPort = 9000)
class PortalLoginE2ETest extends PortalE2EBase {

    @BeforeEach
    void stubOidc(WireMockRuntimeInfo wmRuntimeInfo) {
        // Stub /oauth2/authorize — redirect immediately with test code
        stubFor(get(urlPathEqualTo("/oauth2/authorize"))
            .willReturn(temporaryRedirect(
                baseUrl().replace("/consent/portal", "")
                + "/login/oauth2/code/smart-auth-server"
                + "?code=test-code&state={state}")));

        // Stub /oauth2/token — return a signed test JWT
        stubFor(post(urlPathEqualTo("/oauth2/token"))
            .willReturn(okJson("""
                {
                  "access_token": "%s",
                  "token_type": "Bearer",
                  "id_token": "%s"
                }
                """.formatted(testAccessToken(), testIdToken()))));
    }
}
```

---

## Test scenarios

### Suite 1 — Authentication flows

| # | Scenario | Steps | Assert |
|---|---|---|---|
| A1 | Unauthenticated → redirected to login | GET /consent/portal | URL contains `/login` |
| A2 | OIDC login success → dashboard | Click "Sign in", stub returns valid JWT | URL = /consent/portal, page shows patient name |
| A3 | Login failure → error page | Stub returns error | Page shows error message |
| A4 | Logout → redirected to login page | Click logout | URL contains `/login?logout=true` |
| A5 | Session timeout → re-login required | Invalidate session, GET /consent/portal | Redirect to login |

### Suite 2 — Dashboard

| # | Scenario | Steps | Assert |
|---|---|---|---|
| D1 | Dashboard loads with consent count | Login, GET /consent/portal | Shows active/inactive count |
| D2 | "Grant new access" button navigates to grant form | Login, click button | URL = /consent/portal/grant |
| D3 | "View full history" navigates to history | Login, click link | URL = /consent/portal/history |
| D4 | Empty state — no active consents shown correctly | Login with patient having 0 consents | Page shows "no active consents" message |

### Suite 3 — Grant consent flow

| # | Scenario | Steps | Assert |
|---|---|---|---|
| G1 | Happy path: grant consent with valid inputs | Login → /grant → fill form → submit | Redirect to dashboard, new consent appears |
| G2 | CSRF token present in form | Login → /grant | Form has hidden `_csrf` input with value |
| G3 | Empty actorReference → validation error, no submit | Login → /grant → blank app name → submit | Error message shown, no redirect |
| G4 | Note exceeds 1024 chars → browser maxlength prevents submit | Login → /grant → 1025-char note | Browser prevents submission (maxlength=1024) |
| G5 | HTML injection in actorReference → sanitised | Login → /grant → `<script>alert(1)</script>app` → submit | Stored value has no `<script>` tag |
| G6 | Past periodEnd date → validation error | Login → /grant → periodEnd=yesterday → submit | Error message shown |
| G7 | Valid periodEnd date → consent created | Login → /grant → periodEnd=+1 year → submit | Consent appears in dashboard |
| G8 | Double-submit prevention (button disabled on submit) | Login → /grant → submit | Button disabled after first click |

### Suite 4 — Edit consent flow

| # | Scenario | Steps | Assert |
|---|---|---|---|
| E1 | Edit active consent — change note | Login → /history → edit → change note → submit | Updated note on detail page |
| E2 | Edit inactive consent → not allowed | Login → access /edit/{inactive-id} | Error message shown |
| E3 | Edit other patient's consent → 404 | Login as P1 → access /edit/{P2-consent-id} | 404 / ConsentPortalException |
| E4 | Past periodEnd in edit → validation error | Login → /edit → set periodEnd=yesterday | Error message, no update |
| E5 | CSRF token present in edit form | Login → /edit/{id} | Form has `_csrf` input |

### Suite 5 — Revoke consent flow

| # | Scenario | Steps | Assert |
|---|---|---|---|
| R1 | Happy path: revoke consent | Login → /history → revoke → confirm | Consent shows as inactive |
| R2 | Revoke confirmation page shows consent details | Login → /revoke/{id} | Page shows actor name, resource classes |
| R3 | Cancel revoke → returns to detail | Login → /revoke/{id} → cancel | Back to /history/{id} |
| R4 | No double-submission (onsubmit handler) | Login → /revoke/{id} → submit | Button disabled after submit, only one POST sent |
| R5 | Revoke other patient's consent → 404 | Login as P1 → POST /revoke/{P2-consent-id} | 404 response |

### Suite 6 — History and detail

| # | Scenario | Steps | Assert |
|---|---|---|---|
| H1 | History shows all consent statuses | Login → /history | Active and inactive records shown |
| H2 | Subtitle shows displayName, not raw patientId | Login → /history | "Showing all records for Jane Smith" not "Patient/ePatient-123" |
| H3 | Detail page shows audit events | Login → /history/{id} | Audit trail section visible |
| H4 | Detail of non-existent consent → 404 | Login → /history/99999 | 404 page |
| H5 | Detail of other patient's consent → 404 | Login as P1 → /history/{P2-consent-id} | 404 page |

### Suite 7 — Error handling

| # | Scenario | Steps | Assert |
|---|---|---|---|
| X1 | Error page shows request path (not millisecond timestamp) | Trigger 404 | Error page shows URL path |
| X2 | XSS in URL parameters → not reflected unescaped | GET /consent/portal?msg=<script> | No `<script>` tag in response HTML |
| X3 | Error page accessible without auth | Navigate to /error | Page loads without login redirect |

---

## CI integration

E2E tests should run in a separate Maven profile, not as part of `mvn test`:

```xml
<!-- pom.xml -->
<profile>
  <id>e2e</id>
  <build>
    <plugins>
      <plugin>
        <artifactId>maven-failsafe-plugin</artifactId>
        <executions>
          <execution>
            <goals><goal>integration-test</goal><goal>verify</goal></goals>
          </execution>
        </executions>
        <configuration>
          <includes>**/*E2ETest.java, **/*E2E.java</includes>
        </configuration>
      </plugin>
    </plugins>
  </build>
</profile>
```

Run with: `mvn verify -Pe2e`

GitHub Actions job (add to `.github/workflows/ci.yml`):

```yaml
e2e-tests:
  name: Portal E2E tests (Playwright)
  runs-on: ubuntu-latest
  needs: build-and-test
  steps:
    - uses: actions/checkout@v4
    - uses: actions/setup-java@v4
      with: { java-version: '21', distribution: 'temurin', cache: maven }
    - name: Install Playwright browsers
      run: mvn exec:java -e -D exec.mainClass=com.microsoft.playwright.CLI
              -D exec.args="install chromium" -Pe2e
    - name: Run E2E tests
      run: mvn verify -Pe2e -Dspring.profiles.active=test
```

---

## Estimated effort

| Suite | Scenarios | Est. days |
|---|---|---|
| Setup (base class, WireMock, OIDC stub) | — | 1.0 |
| Suite 1 — Authentication | 5 | 0.5 |
| Suite 2 — Dashboard | 4 | 0.5 |
| Suite 3 — Grant | 8 | 1.5 |
| Suite 4 — Edit | 5 | 1.0 |
| Suite 5 — Revoke | 5 | 1.0 |
| Suite 6 — History/detail | 5 | 0.5 |
| Suite 7 — Error handling | 3 | 0.5 |
| **Total** | **35 scenarios** | **6.5 days** |

Recommended: one QA sprint (2 weeks) covering all suites plus CI integration,
leaving buffer for flake investigation and browser compatibility issues.

---

## Notes on CSRF testing

The portal uses Spring Security CSRF protection (`CsrfFilter`). Thymeleaf automatically
injects `th:action` with the CSRF token. Playwright's `page.fill()` and `page.click()`
exercise the real form submission path including CSRF validation — unlike `MockMvc` which
uses `with(csrf())`. If a Playwright test submits a form and gets a 403 Forbidden response,
the CSRF token is missing or invalid — a real security finding.

Do not disable CSRF in the test profile for E2E tests. The whole point of E2E testing is
to exercise the real security configuration.
