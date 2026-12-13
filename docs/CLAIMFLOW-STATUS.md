# ClaimFlow: build status

The target is the ClaimFlow plan (health-insurance claims processing with explainable fraud triage and a
human-controlled AI document assistant). This repository is the merged InsurAI platform that ClaimFlow is being
built on. This file is the single source of truth for what exists, how it was checked, and what is still to do.

**State in one sentence:** the engines, workflow rules and schema are built and tested (sections 1 to 3), **and a
complete, runnable end-to-end slice now exists in `slice/`**: sign-in, claim, upload, extraction, fraud triage,
investigation, approval with dual control, settlement, audit and an admin console, all running on the real domain
code and checked by 250 HTTP checks, 50 browser checks, a 64-case QA suite and a 25-case browser QA suite. The slice is a JDK-only demonstration (in-memory state,
no database, plain HTML/JS). **The Spring Boot application and the React/MUI frontend are still not wired or
compiled**; the slice proves the rules and the journey, and is the executable specification for that port.

### The runnable slice (`slice/`)

Run it: `scripts/slice/run.sh` then open http://127.0.0.1:8080 (demo password `Demo-pass-2026!`; accounts
`rahul@acme-corp.test` and `priya@acme-corp.test` (policyholders), `officer@`, `officer2@`, `investigator@`,
`admin@`, `admin2@claimflow.test`). Test it: `scripts/slice/test.sh` (backend, over real HTTP) and
`python3 slice/test/ui_test.py <url>` (Playwright). Needs a JDK 21 only.

| Verified in the slice | Evidence |
| --- | --- |
| Front door: bill and discharge summary required before submit; magic-byte type check, 5 MB limit, SHA-256, duplicate file refusal | `SliceE2E` |
| Real sample PDFs read (own PDF text reader), extraction by the real agent (heuristic fallback; no model ran), real fraud engine, real routing policy and state machine | `SliceE2E` |
| Duplicate bill and re-scan flagged and sent to investigation; officer cannot approve while under investigation; investigator cannot approve or pay | `SliceE2E`, UI test |
| Injection PDF flagged for the reviewer and ignored as an instruction | `SliceE2E`, UI test |
| Needs-information loop; rejection must cite a policy clause; letters never mention fraud or scores; claimants never receive risk data | `SliceE2E`, UI test |
| Dual control: assessor cannot approve above the limit, second officer escalates, manager completes; four-eyes | `SliceE2E` |
| Settlement once only (8 concurrent calls, one reference, one audit event) | `SliceE2E` |
| Straight-through is OFF by default; ON only approves small, low-risk, first claims; risky claims never | `SliceE2E` |
| Claim assistant (chat): documents first, so the claim is filled from the bill with no typing; confirms before creating and before submitting; flags amount, hospital, date and name differences in plain words; answers status, policy and timing from claim data; relays officer questions and takes the answer; announces each step; declines to predict outcomes or to approve or pay when told to; never mentions fraud, risk or scores | `SliceE2E` (assistant section), UI test |
| Hash-chained audit log: edit, removal and re-ordering are each detected | `SliceE2E` |
| Auth: 401 without token, no cross-claimant reads (404), role limits (403), self-registered users are policyholders, lockout, session expiry | `SliceE2E` |
| UI: markup in text is shown as text; CSP forbids inline script; no console or CSP errors; no sideways scroll at phone width | UI test + screenshots in `slice/test/screens` |
| The tests can fail: three deliberate bugs (cross-claimant read, missing clause check, non-idempotent settlement) were each caught | mutation run |

**Not verified in the slice:** a live language model (none was available; the heuristic reader ran everywhere, and the chat assistant is a guided, rule-driven conversation, not a free-text model; it understands a fixed set of intents and says so when it does not, English only, no WhatsApp or voice), OCR of
scanned documents (none; an image is marked "could not be read automatically"), persistence (state is lost on
restart), multi-user load, accessibility audit beyond keyboard-visible focus and labels, and any e-mail or SMS
delivery. The member name on a document is not compared with the policyholder or dependants (a gap worth closing
before anything real), and the claim's hospital name is not cross-checked with the bill.

Nothing under `backend/` has been compiled against its Maven dependencies or run as a Spring application (Maven
Central was not reachable where it was built); the slice is the only part that has been run end to end. See [How it was checked](#how-it-was-checked).

---

## 1. Built and checked

| Area | What exists | Where | Checked by |
| --- | --- | --- | --- |
| **Claim fraud rule engine** | Strategy interface, 5 rules (duplicate document/invoice, repeated claims 30d, unusual amount, invoice inconsistency, submission pattern), rule registry (factory), versioned rule set, weighted engine `min(100, sum)`, LOW/MEDIUM/HIGH bands (0-29 / 30-59 / 60-100), per-signal explanation and evidence, failing/disabled/unknown rules isolated | `core/claimfraud/domain` | 31 tests, including the plan's worked example (40+20+15 = 75, HIGH); mutation-checked |
| **AI document extraction** | Strict JSON parser, reply extraction, schema validator, **grounding check** (a value not in the document is rejected), prompt-injection scanner, PII redaction, rule-based fallback extractor, document classifier, discrepancy checker, deterministic summary, verdict-language guard, **bounded self-correcting extraction agent**, grounded summarizer | `core/ai/domain`, `core/ai/application` | 67 unit tests with a scriptable fake model; 7,523-case differential fuzz of the JSON parser against Python's `json` (0 disagreements on accept/reject or content); mutation-checked |
| **Extraction evaluation** | 120 synthetic documents (90 bills, 9 deliberately hard), measured per field | `src/test/resources/ai-golden`, `scripts/ai/generate_golden.py` | easy bills 100%, hard bills 0/9; total-amount precision 100% (81/81, never a wrong amount), recall 90% |
| **Sample documents** | 8 synthetic PDFs: bill, byte-identical copy, re-scan (same invoice, different bytes), inflated bill, bill carrying an injection attempt, discharge summary, prescription, lab report | `docs/demo/sample-documents`, `scripts/ai/make_sample_documents.py` | text extracted and run through the real agent |
| **Claim workflow rules** | New status `NEEDS_INFORMATION` and 5 new edges, `needsInformation()` / `informationProvided()` / `investigationCleared()`, `RoutingPolicy` (a person decides; HIGH to investigation; MEDIUM to officer verification; a score never rejects) | `core/claim/domain` | 14 tests; existing `ClaimStatusTest` updated to the 15-edge machine |
| **Roles** | `Role.INVESTIGATOR` (not in any assess/approve check), platform-role mapping: POLICYHOLDER to customer, CLAIMS_OFFICER to assessor, FRAUD_INVESTIGATOR to investigator, ADMIN to manager | `core/shared/security` | `CallerResolverTest` updated |
| **Document rules** | SHA-256 fingerprint, file-type sniffing by magic bytes (a disguised file is refused) | `core/document/domain` | 6 tests, SHA-256 test vectors |
| **Identity rules** | roles, password policy, login lockout (5 failures, 15 min), e-mail normalisation | `core/identity/domain` | 6 tests |
| **Reviewer assignment** | least-loaded reviewer with stable tie-break; queue priority (risk, then age; waiting-on-claimant last) | `core/claim/domain` | 4 tests |
| **Database schema (V4)** | users, insured members, document fingerprints, fraud rules + versioned config + evaluations + signals, AI jobs/extractions/summaries, info requests, review assignments, investigations, **append-only audit log**, notifications, unique settlement reference | `db/migration/V4__claimflow.sql` | applied on real PostgreSQL 16 after V1-V3; **29 constraint checks**, each rejection asserting the specific constraint that fired |
| **Already in the platform** (from the merged projects, not new) | claim state machine, idempotent claim submission, row-locked workflow with `lock_version`, dual-control approval with limits and self-approval check, once-only settlement, transactional outbox, e-mail notifications, JWT + deny-by-default security, Flyway, Testcontainers ITs, CI, Docker | `core`, `security` | by their original suites (not re-run here) |

**Totals run in this build:** 129 Java domain tests + 29 database checks + the extraction evaluation, all passing.

> Correction to an earlier statement: I said the platform had no optimistic locking. It does: `Claim.lockVersion`
> with a `lock_version` column, plus a row lock that serialises every workflow step. Nothing to build there.

---

## 2. Pending (everything not done)

Ordered by dependency. `[S]` small, `[M]` medium, `[L]` large.

### A. Backend: wiring the built pieces into the running app

1. **`ClaimFlowHooks` port and `ClaimService` edits** `[M]`. Three hook points: before a document is marked uploaded
   (fingerprint it, refuse a mismatched file), during triage (evaluate risk, then `RoutingPolicy.apply`), and after
   triage (route to a reviewer). Until this exists, the "a person decides" rule is **not enforced**: straight-through
   auto-approval is still on.
2. **`ObjectStore.read(key, maxBytes)` and its S3 implementation** `[S]`, needed to fingerprint and to read PDFs.
3. **Identity** `[M]`: `AuthService`, user repository, `PlatformTokenService` in the kernel (JWT issuing),
   `POST /v1/auth/register`, `POST /v1/auth/login`, `GET /v1/auth/me`, admin user management
   (`/v1/admin/users`), persisted lockout, demo user seeder. (Optional refresh token.)
4. **Document fingerprint service and adapter** `[S]`: persist hash and detected type, refuse the same bytes twice on
   one claim, report copies on other claims, add-documents-to-an-existing-claim endpoint.
5. **Claim fraud service** `[M]`: gather `ClaimFacts` from SQL (documents, duplicates by hash and by invoice,
   prior claims, submission times), rule store (admin edit with version bump), evaluation store, endpoints
   `GET/POST/PUT /v1/fraud/rules`, `POST /v1/fraud/claims/{id}/evaluate`, `GET /v1/fraud/claims/{id}/result`,
   `GET /v1/fraud/investigations`.
6. **AI integration** `[L]`: add the Spring AI dependency and Ollama configuration (the version pairing for Boot
   3.5 must be checked), `SpringAiLlmClient` (with a hard timeout), `PdfBoxTextExtractor`, document content source,
   analysis store, async job runner, endpoints `POST /v1/ai/claims/{id}/analyze-documents` (returns a job id),
   `GET .../analysis`, `POST .../summarize`, and **officer verification of extracted values** (re-validated through
   the same parser, then fraud re-evaluation).
7. **Review workflow** `[L]`: queue with priority, assign and auto-assign, request-information and
   provide-information, open investigation, notes, clear or mark action required, approve and reject with
   **mandatory remarks** (`/v1/reviews/...`).
8. **Audit and notifications** `[M]`: audit service writing to `audit_event`, `GET /v1/audit/logs` (admin);
   in-app notifications with `/v1/notifications`; new e-mail templates for the new events (information requested,
   assignment, investigator alert).
9. **Dashboard API** `[M]`: summary, claim trends, risk distribution; date and risk filters; scoped per role.
10. **Insured members** `[S]`: endpoints for the table that exists, and linking a claim to a member with a
    membership check.
11. **Security rules for the new routes** `[S]`: `PlatformSecurityConfig` entries and the public-path list for
    `/v1/auth/*`.
12. **Configuration** `[S]`: `claimflow.*` and `spring.ai.*` in `application.yml`, a straight-through switch (default
    off), Ollama service in compose (optional profile), `.env.example`.
13. **Existing integration tests that will change** `[S]`: any core IT that asserts straight-through approval must
    turn that switch on explicitly once item 1 lands.
14. **New integration tests** `[L]`: end-to-end claim (register, buy policy, submit, upload, analyse, evaluate,
    review, settle), role-based access for every new route, duplicate submission, invalid transitions, concurrent
    settlement, AI timeout and malformed response through the real wiring.
15. **First real build** `[M]`: `mvn verify`, then fix whatever the compiler and tests find. Expect surprises: none of
    the Spring-facing code in this repository has been compiled.

### B. Frontend `[L]`: not started

The existing frontend is the original InsurAI JavaScript UI (react-bootstrap) for the old portal roles. The plan
needs a new **TypeScript + React + Material UI** application:

16. Project setup, typed API client (axios), auth context, role-based routing and layouts.
17. Auth pages and profile.
18. **Policyholder portal**: policies, buy a policy (quote and bind), submit a claim, upload documents, track
    status and history, answer information requests, notifications.
19. **Claims officer workspace**: review queue, claim detail (policy, extracted documents, eligibility/triage
    reasons, risk score and signals), **extraction verification screen**, request information, approve or reject
    with remarks.
20. **Fraud investigator workspace**: high-risk queue, triggered rules with evidence, duplicate-document matches,
    previous claims, notes, clear or require action.
21. **Admin**: users, fraud-rule management, assignments, reports, audit history.
22. **Dashboards with charts and filters** for all four roles.
23. Frontend tests, Docker/nginx update, retire or move the legacy UI.

### C. Platform and versions

24. **Decide Spring Boot 4.1.2 + Spring AI 2.0.2 (the plan) versus staying on Boot 3.5.16 + Spring AI 1.1.x.**
    Both Boot 4.1.2 and Spring AI 2.0.2 exist (released 23 Oct 2026). This build stayed on 3.5.16 because a major
    migration cannot be verified without a compiler. The migration brings Spring Batch 6, Spring Security 7,
    Hibernate 7 and module-split starters; plan time for it.
25. Decide what to do with the transaction-fraud engine and the portal's own claim workflow (both overlap
    ClaimFlow and neither is needed by it).

### D. Documentation (the plan's list)

26. Rewrite `README.md` for ClaimFlow; update `ARCHITECTURE.md`.
27. New: `ER_DIAGRAM.md`, `API_DOCUMENTATION.md`, `FRAUD_ENGINE.md`, `AI_MODULE.md`, `SECURITY.md`, `TESTING.md`,
    `DEPLOYMENT.md`, `DEMO_SCRIPT.md`.
28. Rename `NOTICE.md` to `THIRD_PARTY_NOTICES.md` and list the modifications.
29. Screenshots, the demo walkthrough video, an architecture diagram image.

### E. Scripts and CI

30. A ClaimFlow demo script (the CLM-2026-001 scenario with low, medium and high risk cases); update `demo.sh`
    for the straight-through default.
31. CI: run `scripts/dev/run-domain-tests.sh`, the migration check, and the TypeScript build and tests.

### F. AI operations

32. Choose and pull a local model; run the golden evaluation **against the live model** and compare it with the
    rule-based baseline above.
33. OCR for scanned images (image uploads are currently marked "needs manual review"). Beyond the plan's MVP.

### G. Explicitly outside the MVP (as in the plan)

Kafka-based fraud pipeline for claims, Redis velocity, ML fraud model, distributed tracing, microservices.

---

## 3. How it was checked

Third build round (slice only): outside delivery (e-mail/SMS/WhatsApp with a recording stand-in provider), Hindi and Hinglish in the assistant, and
cashless pre-authorisation with a hospital desk and the 1-hour and 3-hour clocks. Tested by 76 further server-side checks (131 in `scripts/slice/features.sh`)
and 19 browser checks (`slice/test/ui_features2.py`). Every earlier suite still passes (250, 64, 50, 25, 15). Not real: no message is actually sent (no provider
account here), Hindi is keyword matching, and cashless is a slice-level flow with no hospital integration standard (no ABDM/NHCX connection), no document upload from
the hospital, and no real hospital identity check. Still blocked: the real Spring, Postgres and React stack, a live AI model and OCR, which need network access.

Second build round (slice only), also tested: document-level checks, member-list upload with invitation codes and activation, and an
employer (HR) view: 55 server-side checks (`scripts/slice/features.sh`) and 15 browser checks (`slice/test/ui_features.py`). All earlier
suites (250, 64, 50, 25) still pass. Two defects found by these tests and fixed before delivery: a member list over the limit invited 2,000
people before being refused (now all-or-nothing), and a "same wording" rule that would have flagged every patient on a hospital's shared bill template
as a copy (now requires the same patient and the same total). Still not built: everything in section 2 that needs a network, a real model,
OCR, e-mail/SMS/WhatsApp delivery, payments, cashless, hospital-direct submission.

QA round (slice only): 64 server-side QA cases (`scripts/slice/qa.sh`, report in `slice/test/QA-REPORT.md`) and 25 browser QA cases
(`slice/test/ui_qa.py`, report in `slice/test/UI-QA-REPORT.md`), all passing after fixes. Defects found and fixed by it:
a null byte in a URL caused a server error; amounts typed as "₹ 1,00,000" or "Rs. 5000" were refused and "1e9" was accepted;
a staff endpoint validated the request before checking the caller's role; the assistant treated "don't submit" and "that's not correct" as
"yes"; the assistant missed "what documents do I need", "what are the chances" and "when will I get a decision"; every small reply waited
about 40 ms for a network acknowledgement (fixed, p95 now under 5 ms); double-clicking "Create" made two claims; offline errors
read "Failed to fetch"; phone tap targets were 22-28 px. Limits: performance was measured on this sandbox with client and server on one
machine; Chromium only (no Firefox, Safari or real phones); English-only assistant with a few Hinglish phrases; no screen-reader test.

| Check | Result |
| --- | --- |
| All 375 Java files parse as Java 21 (negative control confirmed the parser catches errors) | pass |
| Every reference to this project's own classes resolves (full `javac` pass without dependencies, filtered to internal symbols) | 0 unresolved |
| 129 domain tests run with `scripts/dev/run-domain-tests.sh` | 129 passed |
| Mutation checks (deliberate bugs injected into the fraud engine and AI safeguards) | all detected |
| Migrations V1-V4 from an empty PostgreSQL 16 database, then 29 constraint checks | all pass |
| Architecture rules for the new domain/application code (no Spring, Jackson, JDBC, S3 or PDF types) and module boundaries | no violations |
| **Not done:** `mvn compile`/`mvn verify`, any Spring context startup, any Testcontainers test, Docker build, any end-to-end run, any live model call, any frontend work | |

Re-run what can be re-run:

    scripts/dev/run-domain-tests.sh      # JDK 21 only
    scripts/dev/check-migrations.sh      # needs psql and a PostgreSQL server
    python3 scripts/ai/generate_golden.py | diff - backend/src/test/resources/ai-golden/cases.jsonl
