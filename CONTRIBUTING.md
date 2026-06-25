<!--
  AJ FHIR Consent Manager — Community Edition
  Copyright 2026 AJCommons.org (ajfhir.org)
  Apache License 2.0 — https://www.gnu.org/licenses/lgpl-3.0.html
-->

# Contributing to AJ FHIR Consent Manager

## Core Team

| Contributor | Role | Since |
|---|---|---|
| [@khrani007](https://github.com/khrani007) | Lead developer — enforcement engine, FHIR mapper, portal | Sep 2025 |
| [@vedpr625](https://github.com/vedpr625) | Security engineer — SEC series, ATNA, IHE BALP | Jan 2026 |
| [@sapnat1510](https://github.com/sapnat1510) | Test engineer — E2E suite, test quality, DPG compliance | Feb 2026 |
| [@jamwalakriti5](https://github.com/jamwalakriti5) | DevOps — CI/CD, OpenAPI, licence, DPG submission | May 2026 |

We welcome contributions from the community. See below for how to get started.

---

Thank you for contributing to a Digital Public Good that serves patients and
health systems across Sri Lanka, India, Kenya, and 40 Smart Africa member states.

---

## Before you start

All contributors must sign the **Contributor Licence Agreement (CLA)** before
their first pull request is merged. The CLA preserves our ability to publish
the software under a commercial licence alongside Apache License 2.0.

**How to sign:** When you open your first pull request, the CLA bot will post
a comment. Reply with:

```
I have read the CLA and I agree to the terms of the
AJ FHIR Project Contributor Licence Agreement v1.0.
```

For corporate contributions, email **legal@ajfhir.org** to arrange a signed
corporate CLA before submitting code.

The full CLA text is in [CONTRIBUTING.md § CLA](#contributor-licence-agreement)
below.

---

## Ways to contribute

- **Bug reports** — open a GitHub issue with steps to reproduce
- **Security vulnerabilities** — email security@ajfhir.org privately (see [SECURITY.md](SECURITY.md))
- **Documentation improvements** — fix typos, add examples, improve clarity
- **New EHR connector patterns** — if you have tested with an EHR not documented here
- **Bug fixes** — pick an issue labelled `bug` and comment that you are working on it
- **Test coverage** — additional test cases for edge cases in consent evaluation
- **Translations** — README and portal UI translations for non-English deployments

---

## Development setup

### Requirements

- Java 21 (OpenJDK or Eclipse Temurin)
- Maven 3.9+
- Docker + Docker Compose (for integration tests)
- Git

### Clone and build

```bash
git clone https://github.com/AKHester-Technologies/ajfhir-consent-manager.git
cd ajfhir-consent-manager
mvn test          # 182 tests, should all pass
```

### Run the full local stack

```bash
docker-compose -f docker-compose.dev.yml up -d
# Starts: Consent Manager, HAPI FHIR JPA, Keycloak, PostgreSQL
```

Services:

| Service | URL |
|---|---|
| Consent Manager | http://localhost:8082 |
| HAPI FHIR JPA | http://localhost:8080/fhir |
| Keycloak | http://localhost:9000 |
| Patient portal | http://localhost:8082/consent/portal |

See [TESTING.md](TESTING.md) for test modes including SMART sandbox and
real EHR sandbox testing.

---

## Code standards

### Java style

- Java 21. Use records, sealed classes, and switch expressions where appropriate.
- Constructor injection only — no `@Autowired` on fields.
- No Lombok in new code. Existing Lombok usages will be migrated incrementally.
- All public methods must have Javadoc unless the name is entirely self-explanatory.
- Package structure mirrors the existing layout — do not add top-level packages.

### Security rules (non-negotiable)

- **No patient IDs in log statements** unless they go through `sanitiseLog()` first.
  Log injection is a real risk — crafted JWT claims can forge log entries.
- **No internal state in error responses.** `ConsentExceptionHandler` returns
  generic messages. Exception details are logged server-side only.
- **All JPQL queries must use `@Param` named binding.** No string concatenation
  in queries.
- **Free-text fields must pass through `sanitiseText()`** before storage. This
  strips HTML tags and control characters.
- **New audit event types must use the existing `ConsentAuditEvent.Builder`** and
  include `eventType`, `action`, `outcome`, `patientId`, `agentId`, and `sourceIp`
  where available.

### Healthcare-specific rules

- **Deny-by-default is the law, not a preference.** No code path may return FHIR
  data before `ConsentEnforcementInterceptor` has completed evaluation.
- **Consent period expiry uses UTC explicitly** via `LocalDate.now(ZoneOffset.UTC)`.
  Do not use `LocalDate.now()` — JVM default timezone makes expiry non-deterministic.
- **The consent decision reason must not echo the patient ID** in any deny message.
  This prevents creating a resource existence oracle.

### Testing

- Every bug fix must include a test that fails before the fix and passes after.
- Every new feature must have unit tests and, where possible, integration tests.
- Do not add `@Disabled` tests. If a test cannot be implemented in CE, write a
  comment explaining why and what the Enterprise test would verify.
- Tests run against H2 in-memory with the `test` Spring profile. PostgreSQL-specific
  DDL (partial indexes, `COMMENT ON`) is not executed in CI.

### Commit messages

Use [Conventional Commits](https://www.conventionalcommits.org/):

```
fix: prevent log injection in TokenClaimsExtractor sanitiseLog()
feat: add purpose_of_use field to ConsentAuditEvent
docs: add Cerner introspection configuration example
test: add break-glass audit event integration test
```

Breaking changes must include `BREAKING CHANGE:` in the commit footer.

---

## Pull request process

1. Fork the repository and create a branch from `main`:
   ```bash
   git checkout -b fix/break-glass-audit
   ```

2. Make your changes following the code standards above.

3. Run the full test suite:
   ```bash
   mvn test
   # All 182 tests must pass. No new test failures.
   ```

4. Update `CHANGELOG.md` in the `Unreleased` section with a short description
   of your change and a link to the issue.

5. Open a pull request against `main`. Fill out the PR template (added automatically).

6. Self-review your PR against this checklist:
   - [ ] Tests pass (`mvn test`)
   - [ ] No patient IDs in log statements without `sanitiseLog()`
   - [ ] No internal state in error responses
   - [ ] Javadoc on all new public methods
   - [ ] `CHANGELOG.md` updated
   - [ ] CLA signed (first-time contributors)

7. A maintainer will review within **5 business days**. We may ask for changes.
   Once approved, we will merge and include your change in the next release.

---

## Issue reporting

### Bug reports

Open a GitHub issue with:

- **Version** — `mvn help:evaluate -Dexpression=project.version -q -DforceStdout`
- **Deployment** — Docker / source build / Kubernetes
- **EHR** — Epic / Cerner / Azure AD / Keycloak / other
- **Steps to reproduce** — include curl commands where possible
- **Expected vs actual behaviour**
- **Logs** — sanitised (remove real patient IDs and credentials)

### Feature requests

Open a GitHub issue with the `enhancement` label. Describe the use case —
which country/blueprint requirement drives the request, and what the current
workaround (if any) is.

### Questions

Open a GitHub Discussion (not an Issue) for general questions about configuration,
deployment, or consent model design.

---

## Governance

The AJ FHIR Consent Manager is maintained by **AKHester Technologies**.
Maintainers have final say on what is merged. We follow the spirit of
[OpenSource.guide](https://opensource.guide/) for community governance.

Major decisions (licence changes, breaking API changes, significant architecture
changes) are discussed in GitHub Discussions with a comment period of at least
14 days before a decision is made.

---

## Contributor Licence Agreement

**AJ FHIR Project — Contributor Licence Agreement v1.0**

Thank you for your interest in contributing to the AJ FHIR Consent Manager
(`github.com/AKHester-Technologies/ajfhir-consent-manager`), maintained by
AKHester Technologies ("We", "Us", "Our").

This CLA clarifies the intellectual property licence granted with contributions
from any person or entity ("You"). This licence protects You as a contributor,
protects Us as maintainers, and protects users who rely on the software.

**You must accept this CLA before We can merge your contribution.**

### 1. Definitions

**"Contribution"** means any original work of authorship submitted to Us for
inclusion in the project — code, tests, documentation, configuration files, or
any other material submitted via pull request, issue, email, or any other
communication.

### 2. Grant of copyright licence

You grant to Us and to recipients of software distributed by Us a **perpetual,
worldwide, non-exclusive, no-charge, royalty-free, irrevocable copyright
licence** to reproduce, prepare derivative works of, publicly display, publicly
perform, sublicence, and distribute Your Contributions and such derivative works.

### 3. Grant of patent licence

You grant to Us and to recipients of software distributed by Us a **perpetual,
worldwide, non-exclusive, no-charge, royalty-free, irrevocable patent licence**
to make, have made, use, offer to sell, sell, import, and otherwise transfer
Your Contributions, where such licence applies only to those patent claims
licensable by You that are necessarily infringed by Your Contributions alone
or by the combination of Your Contributions with the work to which You submitted them.

### 4. Dual licensing

You understand and agree that We reserve the right to licence Your Contributions
under any licence, including proprietary licences, in addition to Apache License 2.0.
This allows Us to offer a commercial licence of the AJ FHIR Consent Manager to
organisations that require proprietary modifications. Your open-source rights
under Apache License 2.0 are not affected.

### 5. Representations

- You are legally entitled to grant the above licences.
- If Your employer has rights to IP You create, You have received permission
  from Your employer, or Your employer has waived such rights for Your contributions.
- Each Contribution is Your original creation or You have provided complete
  source details for third-party content.
- Your Contributions do not, to the best of your knowledge, violate any
  third-party intellectual property rights.

### 6. No warranty

You provide Your Contributions on an **"AS IS" BASIS, WITHOUT WARRANTIES OR
CONDITIONS OF ANY KIND**, either express or implied.

### Signing

Reply to the CLA bot comment on your pull request with:

```
I have read the CLA and I agree to the terms of the
AJ FHIR Project Contributor Licence Agreement v1.0.
```

For corporate CLAs: **legal@ajfhir.org**
