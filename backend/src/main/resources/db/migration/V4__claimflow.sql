-- ClaimFlow: identity, insured members, document fingerprints, claim fraud rules, AI analysis, review workflow,
-- audit and notifications. Everything here is additive: V1-V3 are untouched.

-- ---------------------------------------------------------------------------------------------------- identity
create table app_user (
    id              uuid primary key,
    name            text        not null check (length(name) between 1 and 120),
    email           text        not null,
    password_hash   text        not null,
    role            text        not null check (role in ('POLICYHOLDER', 'CLAIMS_OFFICER', 'FRAUD_INVESTIGATOR', 'ADMIN')),
    enabled         boolean     not null default true,
    failed_attempts int         not null default 0,
    locked_until    timestamptz,
    created_at      timestamptz not null,
    last_login_at   timestamptz
);
create unique index app_user_email_key on app_user (lower(email));

-- ------------------------------------------------------------------------------------------ insured members
create table insured_member (
    id            uuid primary key,
    policy_id     uuid        not null references policy (id),
    member_number text        not null unique,
    full_name     text        not null check (length(full_name) between 1 and 120),
    relationship  text        not null check (relationship in ('SELF', 'SPOUSE', 'CHILD', 'PARENT', 'OTHER')),
    date_of_birth date,
    created_at    timestamptz not null
);
create index insured_member_policy on insured_member (policy_id);

-- a claim may say which insured member the treatment was for
create table claim_member (
    claim_id  uuid primary key references claim (id),
    member_id uuid not null references insured_member (id)
);

-- ------------------------------------------------------------------------------------ document fingerprints
create table claim_document_fingerprint (
    document_id     uuid primary key references claim_document (id),
    claim_id        uuid        not null references claim (id),
    sha256          text        not null check (sha256 ~ '^[0-9a-f]{64}$'),
    detected_type   text        not null check (detected_type in ('PDF', 'PNG', 'JPEG')),
    review_status   text        not null default 'PENDING' check (review_status in ('PENDING', 'VERIFIED', 'REJECTED')),
    reviewed_by     text,
    reviewed_at     timestamptz,
    created_at      timestamptz not null
);
create index claim_document_fingerprint_sha on claim_document_fingerprint (sha256);
-- the same bytes twice on one claim is refused at upload; this makes it impossible even if a code path forgets
create unique index claim_document_fingerprint_claim_sha on claim_document_fingerprint (claim_id, sha256);

-- ------------------------------------------------------------------------------------------- claim fraud rules
create table claim_fraud_rule (
    rule_code   text primary key check (rule_code ~ '^[A-Z0-9_]{3,40}$'),
    title       text        not null,
    description text        not null,
    weight      int         not null check (weight between 0 and 100),
    enabled     boolean     not null default true,
    params      jsonb       not null default '{}'::jsonb,
    updated_by  text        not null,
    updated_at  timestamptz not null
);
-- one row; the version goes up with every change, and every evaluation records the version it ran under
create table claim_fraud_config (
    id      int primary key check (id = 1),
    version int not null check (version >= 1)
);
insert into claim_fraud_config (id, version) values (1, 1);

insert into claim_fraud_rule (rule_code, title, description, weight, enabled, params, updated_by, updated_at) values
 ('DUPLICATE_DOCUMENT', 'Duplicate invoice or document',
  'A document or invoice on this claim was already submitted on another claim.', 40, true, '{}', 'system', now()),
 ('REPEATED_CLAIMS_30D', 'Repeated claims within the window',
  'The policyholder reported other claims shortly before this one.', 20, true,
  '{"windowDays":"30","minPriorClaims":"1"}', 'system', now()),
 ('UNUSUAL_AMOUNT', 'Unusual claim amount',
  'The amount is far above this policyholder''s history, or close to the whole coverage limit.', 15, true,
  '{"multiplier":"3.0","minHistory":"2","coverageShare":"0.9"}', 'system', now()),
 ('INVOICE_INCONSISTENCY', 'Invoice inconsistent with the claim',
  'Verified invoice data contradicts the claim form (amount or dates).', 15, true,
  '{"tolerancePct":"5","billWindowDays":"45","requireVerified":"true"}', 'system', now()),
 ('SUSPICIOUS_SUBMISSION_PATTERN', 'Suspicious submission pattern',
  'A burst of submissions by the same policyholder, or a claim very soon after the policy began.', 10, true,
  '{"burstCount":"3","burstHours":"24","earlyDays":"7"}', 'system', now());

create table claim_fraud_evaluation (
    id               uuid primary key,
    claim_id         uuid        not null references claim (id),
    risk_score       int         not null check (risk_score between 0 and 100),
    risk_level       text        not null check (risk_level in ('LOW', 'MEDIUM', 'HIGH')),
    rule_set_version int         not null,
    rule_snapshot    jsonb       not null,
    skipped          jsonb       not null default '[]'::jsonb,
    trigger_event    text        not null,
    evaluated_by     text        not null,
    evaluated_at     timestamptz not null
);
create index claim_fraud_evaluation_claim on claim_fraud_evaluation (claim_id, evaluated_at desc);

create table claim_fraud_signal (
    id            bigserial primary key,
    evaluation_id uuid  not null references claim_fraud_evaluation (id),
    rule_code     text  not null,
    weight        int   not null,
    explanation   text  not null,
    evidence      jsonb not null default '{}'::jsonb
);
create index claim_fraud_signal_evaluation on claim_fraud_signal (evaluation_id);

-- ------------------------------------------------------------------------------------------------ AI analysis
create table ai_analysis_job (
    id           uuid primary key,
    claim_id     uuid        not null references claim (id),
    status       text        not null check (status in ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED')),
    requested_by text        not null,
    model        text        not null,
    prompt_version text      not null,
    error        text,
    created_at   timestamptz not null,
    started_at   timestamptz,
    finished_at  timestamptz
);
create index ai_analysis_job_claim on ai_analysis_job (claim_id, created_at desc);

-- the latest reading of each document; re-analysis replaces it unless a person has already verified it
create table ai_extraction (
    id              uuid primary key,
    job_id          uuid        not null references ai_analysis_job (id),
    claim_id        uuid        not null references claim (id),
    document_id     uuid        not null unique references claim_document (id),
    doc_type        text        not null,
    fields          jsonb       not null,
    warnings        jsonb       not null default '[]'::jsonb,
    source          text        not null check (source in ('LLM', 'HEURISTIC', 'NONE')),
    attempts        int         not null default 0,
    status          text        not null check (status in ('NEEDS_VERIFICATION', 'VERIFIED', 'UNSUPPORTED', 'FAILED')),
    trace           jsonb       not null default '[]'::jsonb,
    verified_by     text,
    verified_at     timestamptz,
    created_at      timestamptz not null
);
create index ai_extraction_claim on ai_extraction (claim_id);
create index ai_extraction_invoice on ai_extraction ((fields ->> 'invoiceNumber')) where fields ->> 'invoiceNumber' is not null;

create table ai_claim_summary (
    claim_id      uuid primary key references claim (id),
    job_id        uuid        not null references ai_analysis_job (id),
    summary       text        not null,
    source        text        not null check (source in ('MODEL', 'FACTS')),
    discrepancies jsonb       not null default '[]'::jsonb,
    created_at    timestamptz not null
);

-- --------------------------------------------------------------------------------------------- review workflow
create table claim_info_request (
    id           uuid primary key,
    claim_id     uuid        not null references claim (id),
    requested_by text        not null,
    message      text        not null check (length(message) between 5 and 2000),
    requested_at timestamptz not null,
    resolved_at  timestamptz,
    resolved_by  text,
    response     text
);
-- a claim waits on at most one request at a time
create unique index claim_info_request_one_open on claim_info_request (claim_id) where resolved_at is null;

create table review_assignment (
    claim_id    uuid primary key references claim (id),
    reviewer    text        not null,
    queue       text        not null check (queue in ('REVIEW', 'INVESTIGATION')),
    assigned_by text        not null,
    assigned_at timestamptz not null
);
create index review_assignment_reviewer on review_assignment (reviewer);

create table investigation (
    claim_id     uuid primary key references claim (id),
    status       text        not null check (status in ('OPEN', 'CLEARED', 'ACTION_REQUIRED')),
    opened_by    text        not null,
    opened_at    timestamptz not null,
    closed_by    text,
    closed_at    timestamptz,
    outcome_note text
);

create table investigation_note (
    id       bigserial primary key,
    claim_id uuid        not null references claim (id),
    author   text        not null,
    note     text        not null check (length(note) between 1 and 4000),
    at       timestamptz not null
);
create index investigation_note_claim on investigation_note (claim_id, at);

-- ---------------------------------------------------------------------------------------------------- audit
create table audit_event (
    id          bigserial primary key,
    at          timestamptz not null,
    actor       text        not null,
    actor_role  text,
    action      text        not null,
    entity_type text        not null,
    entity_id   text        not null,
    before_state jsonb,
    after_state  jsonb,
    note        text
);
create index audit_event_entity on audit_event (entity_type, entity_id, at);
create index audit_event_at on audit_event (at desc);

-- append-only, enforced where it cannot be forgotten: not even a bug can rewrite history
create function audit_event_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'audit_event is append-only';
end $$;
create trigger audit_event_no_change before update or delete on audit_event
    for each row execute function audit_event_append_only();
create trigger audit_event_no_truncate before truncate on audit_event
    for each statement execute function audit_event_append_only();

-- ------------------------------------------------------------------------------------------- notifications
create table user_notification (
    id          uuid primary key,
    recipient   text        not null,
    title       text        not null,
    message     text        not null,
    entity_type text,
    entity_id   text,
    is_read     boolean     not null default false,
    created_at  timestamptz not null
);
create index user_notification_recipient on user_notification (recipient, is_read, created_at desc);

-- -------------------------------------------------------------------------------------------------- settlement
-- the claim is already the primary key (so a claim settles once); the reference must be unique too
alter table settlement add constraint settlement_gateway_ref_key unique (gateway_ref);
