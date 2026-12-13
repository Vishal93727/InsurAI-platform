\set ON_ERROR_STOP on
\pset tuples_only on
-- fixtures (any failure here aborts the script, so a broken fixture can never masquerade as a passing test)
insert into product_version (product_id, version, line, name, coverages, riders, rating, claim_rules, created_by)
 values ('health-shield', 1, 'HEALTH', 'Health Shield', '[]', '[]', '{}', '{}', 'seed');
insert into policy (id, seq, number, holder_subject, holder_name, holder_email, product_id, product_version, status, first_start, term_start, term_end, created_at)
 values ('11111111-1111-1111-1111-111111111111', 1, 'POL-1', 'h@example.test', 'H', 'h@example.test', 'health-shield', 1, 'ACTIVE', now(), now(), now() + interval '1 year', now());
insert into claim (id, number, policy_id, coverage_code, loss_date, reported_at, claimed_minor, reserve_minor, status, payout_token, description, documents_required, created_by)
 values ('22222222-2222-2222-2222-222222222222', 'CLM-2026-000001', '11111111-1111-1111-1111-111111111111', 'HOSPITALISATION', now(), now(), 4500000, 4000000, 'ASSESSMENT', 'tok', 'x', 1, 'h@example.test');
insert into claim_document (id, claim_id, object_key, file_name, content_type, size_bytes, status, created_at)
 values ('33333333-3333-3333-3333-333333333333', '22222222-2222-2222-2222-222222222222', 'k', 'bill.pdf', 'application/pdf', 10, 'UPLOADED', now());
\set ON_ERROR_STOP off

create table test_result (ok boolean, label text, detail text);
-- must succeed
create function expect_ok(label text, stmt text) returns void language plpgsql as $$
declare n bigint;
begin
  execute stmt; get diagnostics n = row_count;
  if n = 0 then insert into test_result values (false, label, 'statement matched no rows: the test proves nothing');
  else insert into test_result values (true, label, 'accepted'); end if;
exception when others then insert into test_result values (false, label, 'unexpectedly rejected: ' || sqlerrm); end $$;
-- must be rejected, and BY the named constraint/trigger (not by some unrelated error)
create function expect_reject(label text, stmt text, because text) returns void language plpgsql as $$
begin
  execute stmt; insert into test_result values (false, label, 'was accepted');
exception when others then
  if position(because in sqlerrm) > 0 then insert into test_result values (true, label, 'rejected by ' || because);
  else insert into test_result values (false, label, 'rejected, but for the wrong reason: ' || sqlerrm); end if; end $$;

select expect_ok('audit event can be appended', $q$insert into audit_event (at, actor, action, entity_type, entity_id) values (now(), 'a', 'X', 'claim', '1')$q$);
select expect_reject('audit event cannot be updated',   $q$update audit_event set actor='b'$q$, 'audit_event is append-only');
select expect_reject('audit event cannot be deleted',   $q$delete from audit_event$q$, 'audit_event is append-only');
select expect_reject('audit event cannot be truncated', $q$truncate audit_event$q$, 'audit_event is append-only');

select expect_ok('first info request', $q$insert into claim_info_request (id, claim_id, requested_by, message, requested_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'o', 'please send the discharge summary', now())$q$);
select expect_reject('a second OPEN request on the same claim', $q$insert into claim_info_request (id, claim_id, requested_by, message, requested_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'o', 'and the prescription too', now())$q$, 'claim_info_request_one_open');
select expect_ok('resolving the first request', $q$update claim_info_request set resolved_at = now(), resolved_by='h', response='sent' where resolved_at is null$q$);
select expect_ok('a new request once the first is resolved', $q$insert into claim_info_request (id, claim_id, requested_by, message, requested_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'o', 'one more thing please', now())$q$);
select expect_reject('info request message too short', $q$insert into claim_info_request (id, claim_id, requested_by, message, requested_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 'o', 'no', now())$q$, 'claim_info_request_message_check');

select expect_ok('document fingerprint', $q$insert into claim_document_fingerprint (document_id, claim_id, sha256, detected_type, created_at) values ('33333333-3333-3333-3333-333333333333', '22222222-2222-2222-2222-222222222222', repeat('a',64), 'PDF', now())$q$);
select expect_ok('a second document on the claim (different hash)', $q$insert into claim_document (id, claim_id, object_key, file_name, content_type, size_bytes, status, created_at) values ('44444444-4444-4444-4444-444444444444', '22222222-2222-2222-2222-222222222222', 'k2', 'b2.pdf', 'application/pdf', 10, 'UPLOADED', now())$q$);
select expect_reject('the same sha256 again on one claim', $q$insert into claim_document_fingerprint (document_id, claim_id, sha256, detected_type, created_at) values ('44444444-4444-4444-4444-444444444444', '22222222-2222-2222-2222-222222222222', repeat('a',64), 'PDF', now())$q$, 'claim_document_fingerprint_claim_sha');
select expect_reject('a malformed sha256', $q$insert into claim_document_fingerprint (document_id, claim_id, sha256, detected_type, created_at) values ('44444444-4444-4444-4444-444444444444', '22222222-2222-2222-2222-222222222222', 'NOT-A-HASH', 'PDF', now())$q$, 'claim_document_fingerprint_sha256_check');
select expect_reject('an unsupported detected type', $q$update claim_document_fingerprint set detected_type='EXE' where claim_id = '22222222-2222-2222-2222-222222222222'$q$, 'claim_document_fingerprint_detected_type_check');

select expect_ok('a user', $q$insert into app_user (id, name, email, password_hash, role, created_at) values (gen_random_uuid(), 'R', 'Rahul@Example.test', 'h', 'POLICYHOLDER', now())$q$);
select expect_reject('the same e-mail in another case', $q$insert into app_user (id, name, email, password_hash, role, created_at) values (gen_random_uuid(), 'R2', 'rahul@example.TEST', 'h', 'ADMIN', now())$q$, 'app_user_email_key');
select expect_reject('an unknown role', $q$insert into app_user (id, name, email, password_hash, role, created_at) values (gen_random_uuid(), 'X', 'x@example.test', 'h', 'ROOT', now())$q$, 'app_user_role_check');

select expect_ok('a settlement', $q$insert into settlement (claim_id, amount_minor, gateway_ref, settled_by, at) values ('22222222-2222-2222-2222-222222222222', 4000000, 'ref-1', 'm', now())$q$);
select expect_reject('settling the same claim twice', $q$insert into settlement (claim_id, amount_minor, gateway_ref, settled_by, at) values ('22222222-2222-2222-2222-222222222222', 4000000, 'ref-2', 'm', now())$q$, 'settlement_pkey');
insert into claim (id, number, policy_id, coverage_code, loss_date, reported_at, claimed_minor, reserve_minor, status, payout_token, description, documents_required, created_by)
 values ('55555555-5555-5555-5555-555555555555', 'CLM-2026-000002', '11111111-1111-1111-1111-111111111111', 'HOSPITALISATION', now(), now(), 100, 100, 'ASSESSMENT', 'tok2', 'x', 1, 'h@example.test');
select expect_reject('reusing a settlement reference on another claim', $q$insert into settlement (claim_id, amount_minor, gateway_ref, settled_by, at) values ('55555555-5555-5555-5555-555555555555', 100, 'ref-1', 'm', now())$q$, 'settlement_gateway_ref_key');

select expect_reject('risk score above 100', $q$insert into claim_fraud_evaluation (id, claim_id, risk_score, risk_level, rule_set_version, rule_snapshot, trigger_event, evaluated_by, evaluated_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 101, 'HIGH', 1, '[]', 't', 'x', now())$q$, 'claim_fraud_evaluation_risk_score_check');
select expect_reject('a risk level outside the bands', $q$insert into claim_fraud_evaluation (id, claim_id, risk_score, risk_level, rule_set_version, rule_snapshot, trigger_event, evaluated_by, evaluated_at) values (gen_random_uuid(), '22222222-2222-2222-2222-222222222222', 50, 'EXTREME', 1, '[]', 't', 'x', now())$q$, 'claim_fraud_evaluation_risk_level_check');
select expect_reject('a fraud-rule weight over 100', $q$update claim_fraud_rule set weight = 101 where rule_code='UNUSUAL_AMOUNT'$q$, 'claim_fraud_rule_weight_check');
select expect_reject('a rule code with a space', $q$insert into claim_fraud_rule (rule_code, title, description, weight, updated_by, updated_at) values ('bad code', 't', 'd', 5, 'x', now())$q$, 'claim_fraud_rule_rule_code_check');
select expect_reject('a second rule-set version row', $q$insert into claim_fraud_config (id, version) values (2, 1)$q$, 'claim_fraud_config_id_check');
select expect_ok('the rule-set version can be bumped', $q$update claim_fraud_config set version = version + 1$q$);

select expect_reject('an investigation with an invalid status', $q$insert into investigation (claim_id, status, opened_by, opened_at) values ('22222222-2222-2222-2222-222222222222', 'MAYBE', 'i', now())$q$, 'investigation_status_check');
select expect_reject('a review queue other than REVIEW/INVESTIGATION', $q$insert into review_assignment (claim_id, reviewer, queue, assigned_by, assigned_at) values ('22222222-2222-2222-2222-222222222222', 'r', 'LUNCH', 'a', now())$q$, 'review_assignment_queue_check');
select expect_reject('an AI extraction with no such document', $q$insert into ai_extraction (id, job_id, claim_id, document_id, doc_type, fields, source, status, created_at) values (gen_random_uuid(), gen_random_uuid(), '22222222-2222-2222-2222-222222222222', '33333333-3333-3333-3333-333333333333', 'MEDICAL_BILL', '{}', 'LLM', 'NEEDS_VERIFICATION', now())$q$, 'ai_extraction_job_id_fkey');

select case when ok then 'PASS  ' else 'FAIL  ' end || label || ' -- ' || detail from test_result order by ok, label;
select 'summary: ' || count(*) filter (where ok) || ' passed, ' || count(*) filter (where not ok) || ' failed' from test_result;
