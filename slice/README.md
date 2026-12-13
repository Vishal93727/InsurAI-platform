# ClaimFlow runnable slice

A complete claims journey you can click through, built on the platform's real domain code (fraud engine,
extraction agent, routing policy, claim state machine, approval chain, reviewer assignment). JDK 21 only: no Maven,
no npm, no database. State is in memory.

    scripts/slice/run.sh            # http://127.0.0.1:8080
    scripts/slice/test.sh           # 250 backend checks over real HTTP
    scripts/slice/features.sh       # 131 checks: document checks, invitations, HR view, outside delivery, Hindi, cashless
    python3 slice/test/ui_features.py http://127.0.0.1:8080   # 15 browser checks: HR page, activation, document checks
    python3 slice/test/ui_features2.py http://127.0.0.1:8080  # 19 browser checks: cashless, contact settings, Hindi chat
    scripts/slice/qa.sh             # 64 professional QA cases: functional, negative, security, concurrency, assistant, performance (writes slice/test/QA-REPORT.md)
    python3 slice/test/ui_qa.py http://127.0.0.1:8080     # 25 browser QA cases: responsive, keyboard, accessibility, navigation, offline
    python3 slice/test/ui_test.py http://127.0.0.1:8080   # 50 browser checks + screenshots (needs Playwright)

Demo password `Demo-pass-2026!`. Accounts: `rahul@acme-corp.test`, `priya@acme-corp.test` (policyholders),
`officer@`, `officer2@`, `investigator@`, `admin@`, `admin2@claimflow.test`.
Policyholders land on the **claim assistant**: attach the bill and discharge summary with the paperclip and it fills in the claim,
checks the pack, asks you to confirm, submits, and then keeps you informed. It never promises an outcome.
Try the sample PDFs in `docs/demo/sample-documents`: the bill, then the copy or re-scan from another account, then the
injection bill.

Optional model: set `OLLAMA_URL` (and `OLLAMA_MODEL`) to let a local model read documents; without it the built-in
pattern reader runs and every document is marked "machine-read, not yet verified". That path is untested live.

Principles it enforces: AI prepares, a person decides; no score approves, rejects or pays; claimants never see fraud
information; a rejection must cite a policy clause; straight-through approval is off until an admin turns it on.

This is a demonstration slice, not production: see `docs/CLAIMFLOW-STATUS.md` for what is and is not verified.

## Added after the first build
- **Document checks** (staff only, `DocChecks.java`): bill arithmetic (lines vs sub total vs grand total), PDF properties (editing program, changed after creation, created before the bill date), AI-image markers written into a file, near-identical pictures across claims (perceptual hash, survives resizing and re-saving), a bill copied with only the invoice number changed, patient and hospital agreeing across documents. Findings route a claim to a person; they never reject. File properties can be removed, so a clean file proves nothing.
- **Member onboarding**: an HR user (`hr@acme-corp.test`) uploads a CSV of `email,name`; each person gets a one-time code (14 days, 5 wrong tries locks it, stored only as a hash) and activates with e-mail + code + a password. `OPEN_REGISTRATION=false` closes self-registration so accounts come only from member lists. Codes are shown to HR once instead of being e-mailed (no mail service here).
- **HR view**: counts of members, invitations and claims by stage; hidden below 5 claims; never names, documents, amounts or anything about checking.

## Added in the third round
- **Outside delivery** (`Delivery.java`): e-mail, SMS and WhatsApp messages with a provider plug. Every message is only a pointer ("there is an update on claim CLM-..., sign in"); no amounts, reasons or medical words leave the app. A member chooses channels in Contact settings; SMS and WhatsApp need an Indian mobile number and consent. Failed sends are retried with back-off (2 and 4 minutes), then marked FAILED. **This build ships a recording stand-in provider: no real e-mail, SMS or WhatsApp account exists here, so nothing is actually sent.** A real provider implements `Delivery.Provider.send`.
- **Hindi and Hinglish** (`Hindi.java`): status, documents, timing, policy, complaints, starting a claim, hello, the "will it be paid" refusal and the "approve my claim" refusal, in Devanagari (answered in Devanagari) and Roman letters (answered in Roman letters). Keyword-based, not a language model; other sentences get a polite Hindi fallback with examples.
- **Cashless pre-authorisation and the hospital desk**: a hospital desk user (`desk@citycare.test`) sends a request for a member (by policy number). A 1-hour decision clock and, after discharge, a 3-hour final-authorisation clock run; overdue ones are flagged and written once to the audit log; late decisions are shown as LATE. Officers approve (up to their limit; above it needs a manager), ask the hospital, or decline the cashless request only (the member can still claim a reimbursement). An increase at final authorisation needs a different person. The hospital never sees checks or risk; the member sees status and reasons. The slice treats the clock as running while a question is open (conservative). The hospital desk is a slice-level user kind, not a new domain role, so the real stack would need a role and a migration.
