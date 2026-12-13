package claimflow.slice;

import claimflow.slice.Model.AuditEvent;
import claimflow.slice.Model.ClaimRec;
import claimflow.slice.Model.Doc;
import claimflow.slice.Model.Event;
import claimflow.slice.Model.InfoRequest;
import claimflow.slice.Model.Invite;
import claimflow.slice.Model.PreAuth;
import claimflow.slice.Model.Notification;
import claimflow.slice.Model.Note;
import claimflow.slice.Model.Session;
import claimflow.slice.Model.User;
import com.insurai.platform.core.ai.application.ClaimSummarizer;
import com.insurai.platform.core.ai.application.ExtractionAgent;
import com.insurai.platform.core.ai.application.LlmClient;
import com.insurai.platform.core.ai.domain.Discrepancy;
import com.insurai.platform.core.ai.domain.DiscrepancyChecker;
import com.insurai.platform.core.ai.domain.DocumentType;
import com.insurai.platform.core.ai.domain.Extraction;
import com.insurai.platform.core.ai.domain.Parsing;
import com.insurai.platform.core.claim.domain.ApprovalChain;
import com.insurai.platform.core.claim.domain.ApprovalDecision;
import com.insurai.platform.core.claim.domain.Authority;
import com.insurai.platform.core.claim.domain.Claim;
import com.insurai.platform.core.claim.domain.ClaimStatus;
import com.insurai.platform.core.claim.domain.ReviewerAssigner;
import com.insurai.platform.core.claim.domain.RoutingPolicy;
import com.insurai.platform.core.claim.domain.Transition;
import com.insurai.platform.core.claim.domain.Triage;
import com.insurai.platform.core.claim.domain.TriageResult;
import com.insurai.platform.core.claimfraud.domain.ClaimFacts;
import com.insurai.platform.core.claimfraud.domain.FraudEngine;
import com.insurai.platform.core.claimfraud.domain.FraudRuleRegistry;
import com.insurai.platform.core.claimfraud.domain.FraudSignal;
import com.insurai.platform.core.claimfraud.domain.RuleConfig;
import com.insurai.platform.core.claimfraud.domain.RuleSet;
import com.insurai.platform.core.document.domain.FileSignature;
import com.insurai.platform.core.document.domain.Sha256;
import com.insurai.platform.core.fraud.domain.FraudScore;
import com.insurai.platform.core.identity.domain.AppRole;
import com.insurai.platform.core.identity.domain.Emails;
import com.insurai.platform.core.identity.domain.LoginThrottle;
import com.insurai.platform.core.identity.domain.PasswordPolicy;
import com.insurai.platform.core.product.domain.ClaimRules;
import com.insurai.platform.core.product.domain.Coverage;
import com.insurai.platform.core.shared.domain.DomainRuleException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Everything ClaimFlow does, on top of the platform's own domain rules: the fraud engine, the extraction agent, the
 * claim state machine, the routing policy, the approval chain and the reviewer assigner. No model or risk score ever
 * approves, rejects or pays a claim: those are methods that need a signed-in person with the right role.
 *
 * <p>State is in memory and guarded by one lock, which is enough for a demonstration slice and makes the
 * once-only settlement trivially safe. A production build keeps the same rules over PostgreSQL.
 */
final class Service {

    record Config(int slaHours, boolean allowPlainText, boolean stpEnabled, long assessorMaxMinor,
                  long managerMaxMinor, boolean openRegistration) {
        static Config defaults() {
            return new Config(720, true, false, 10_000_000L, 50_000_000L, true);
        }
    }

    static final long MAX_UPLOAD = 5L * 1024 * 1024;
    static final long SUM_INSURED_MINOR = 50_000_000L;
    static final ClaimRules RULES = new ClaimRules(2_500_000L, 30, 90, 90, 2, 0.30, 0.60);
    static final Coverage COVERAGE = new Coverage("HOSPITALISATION", "Hospitalisation", SUM_INSURED_MINOR, 100_000L);
    static final LocalDate GROUP_POLICY_START = LocalDate.of(2025, 4, 1);
    static final Set<DocumentType> REQUIRED = Set.of(DocumentType.MEDICAL_BILL, DocumentType.DISCHARGE_SUMMARY);
    private static final String DUMMY_HASH = Passwords.hash("Dummy-password-1A");
    private static final Duration SESSION_TTL = Duration.ofHours(8);

    /** Sample policy wording, for demonstration only. A rejection must cite one of these. */
    static final Map<String, String[]> CLAUSES = new LinkedHashMap<>();

    static {
        CLAUSES.put("2.1", new String[] {"Waiting period",
                "Claims for treatment within 30 days of cover starting are not payable, except for accidents."});
        CLAUSES.put("4.2", new String[] {"Non-medical items",
                "Items that are not medical in nature, such as registration fees and toiletries, are not payable."});
        CLAUSES.put("5.1", new String[] {"Cosmetic treatment",
                "Treatment that is cosmetic or aesthetic, and not medically necessary, is not payable."});
        CLAUSES.put("6.3", new String[] {"Documents not provided",
                "A claim cannot be paid until the required documents are provided after we ask for them."});
        CLAUSES.put("7.1", new String[] {"Above the sum insured",
                "Nothing is payable above the sum insured, and the deductible is always borne by the member."});
        CLAUSES.put("8.2", new String[] {"Duplicate claim",
                "The same expense cannot be claimed twice, on this policy or any other."});
        CLAUSES.put("9.1", new String[] {"Misrepresentation",
                "A claim that rests on false or misleading information is not payable."});
    }

    private final Clock clock;
    private final LlmClient llm;
    private final FraudRuleRegistry registry = FraudRuleRegistry.standard();
    private final FraudEngine engine = new FraudEngine(registry);
    private final Map<String, User> users = new LinkedHashMap<>();
    private final Map<String, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, ClaimRec> claims = new LinkedHashMap<>();
    private final List<AuditEvent> audit = new ArrayList<>();
    private final List<Notification> notifications = new ArrayList<>();
    private RuleSet ruleSet = RuleSet.initial(registry);
    private Config cfg;
    private int claimCounter;
    private int policyCounter;

    Service(Clock clock, LlmClient llm, Config cfg) {
        this.clock = clock;
        this.llm = llm;
        this.cfg = cfg;
    }

    // ------------------------------------------------------------------------------------------ people

    synchronized void seedDemo(String demoPassword) {
        addStaff("officer@claimflow.test", "Asha Menon", AppRole.CLAIMS_OFFICER, demoPassword);
        addStaff("officer2@claimflow.test", "Vikram Rao", AppRole.CLAIMS_OFFICER, demoPassword);
        addStaff("investigator@claimflow.test", "Meera Iyer", AppRole.FRAUD_INVESTIGATOR, demoPassword);
        addStaff("admin@claimflow.test", "Dev Kapoor", AppRole.ADMIN, demoPassword);
        addStaff("admin2@claimflow.test", "Nisha Bose", AppRole.ADMIN, demoPassword);
        User hrUser = new User("hr@acme-corp.test", "Kavita Joshi", AppRole.POLICYHOLDER, Passwords.hash(demoPassword));
        hrUser.hr = true;
        User desk = new User("desk@citycare.test", "City Care Hospital, billing desk", AppRole.POLICYHOLDER, Passwords.hash(demoPassword));
        desk.hospitalDesk = "City Care Hospital";
        desk.company = "City Care Hospital";
        users.put(desk.email, desk);
        issuePolicy(hrUser);
        users.put(hrUser.email, hrUser);
        for (String[] p : new String[][] {{"rahul@acme-corp.test", "Rahul Sharma"}, {"priya@acme-corp.test", "Priya Nair"}}) {
            User u = new User(p[0], p[1], AppRole.POLICYHOLDER, Passwords.hash(demoPassword));
            issuePolicy(u);
            users.put(u.email, u);
        }
    }

    private void addStaff(String email, String name, AppRole role, String password) {
        users.put(email, new User(email, name, role, Passwords.hash(password)));
    }

    private void issuePolicy(User u) {
        u.policyId = UUID.randomUUID();
        u.policyNo = String.format(Locale.ROOT, "ACME-GH-%04d", ++policyCounter);
        u.policyStart = GROUP_POLICY_START;
    }

    synchronized User register(String email, String password, String name) {
        if (!cfg.openRegistration()) {
            throw new ApiException(403, "registration-closed", "accounts are created from your employer's member list; ask your HR team for an invitation");
        }
        String norm = Emails.normalise(email).orElseThrow(
                () -> ApiException.badRequest("invalid-email", "that does not look like an e-mail address"));
        List<String> problems = PasswordPolicy.problems(password, norm);
        if (!problems.isEmpty()) {
            throw ApiException.badRequest("weak-password", "password " + String.join("; ", problems));
        }
        String n = name == null ? "" : name.strip();
        if (n.length() < 2 || n.length() > 80) {
            throw ApiException.badRequest("invalid-name", "enter your name (2 to 80 characters)");
        }
        if (users.containsKey(norm)) {
            throw ApiException.conflict("email-taken", "an account with that e-mail already exists");
        }
        User u = new User(norm, n, AppRole.POLICYHOLDER, Passwords.hash(password)); // the role is never caller-chosen
        issuePolicy(u);
        users.put(norm, u);
        audit(norm, "POLICYHOLDER", "REGISTERED", null, "policy " + u.policyNo);
        return u;
    }

    synchronized String login(String email, String password) {
        Instant now = clock.instant();
        String norm = Emails.normalise(email).orElse("");
        User u = users.get(norm);
        if (u == null || password == null) {
            Passwords.matches(String.valueOf(password), DUMMY_HASH); // same work whether or not the account exists
            throw ApiException.unauthorized("incorrect e-mail or password");
        }
        if (LoginThrottle.isLocked(u.lockedUntil, now)) {
            throw new ApiException(429, "locked", "too many failed attempts; try again in 15 minutes");
        }
        if (!Passwords.matches(password, u.hash)) {
            LoginThrottle.State s = LoginThrottle.onFailure(u.failedAttempts, u.lockedUntil, now);
            u.failedAttempts = s.failedAttempts();
            u.lockedUntil = s.lockedUntil();
            audit(u.email, u.role.name(), s.lockedUntil() != null ? "LOGIN_LOCKED" : "LOGIN_FAILED", null, "");
            throw ApiException.unauthorized("incorrect e-mail or password");
        }
        LoginThrottle.State ok = LoginThrottle.onSuccess();
        u.failedAttempts = ok.failedAttempts();
        u.lockedUntil = ok.lockedUntil();
        String token = Passwords.token();
        sessions.put(token, new Session(u.email, now.plus(SESSION_TTL)));
        audit(u.email, u.role.name(), "LOGIN", null, "");
        return token;
    }

    synchronized User authenticate(String token) {
        if (token == null || token.isEmpty()) {
            return null;
        }
        Session s = sessions.get(token);
        if (s == null) {
            return null;
        }
        if (!s.expires().isAfter(clock.instant())) {
            sessions.remove(token);
            return null;
        }
        return users.get(s.email());
    }

    synchronized void logout(String token) {
        sessions.remove(token);
    }

    // ------------------------------------------------------------------------------- cashless pre-authorisation

    /** IRDAI: a cashless request is decided within 1 hour, and the final authorisation at discharge within 3 hours. */
    static final Duration PREAUTH_DECISION_WINDOW = Duration.ofHours(1);
    static final Duration PREAUTH_DISCHARGE_WINDOW = Duration.ofHours(3);
    private final Map<UUID, PreAuth> preauths = new LinkedHashMap<>();
    private int preauthCounter;

    private void requireDesk(User u) {
        if (u.role != AppRole.POLICYHOLDER || u.hospitalDesk == null) {
            throw ApiException.forbidden("only a hospital billing desk can do this");
        }
    }

    private PreAuth deskPreauth(User desk, UUID id) {
        requireDesk(desk);
        PreAuth p = preauths.get(id);
        if (p == null || !p.hospital.equals(desk.hospitalDesk)) {
            throw ApiException.notFound("cashless request");
        }
        return p;
    }

    private PreAuth anyPreauth(UUID id) {
        PreAuth p = preauths.get(id);
        if (p == null) {
            throw ApiException.notFound("cashless request");
        }
        return p;
    }

    private long committedMinor(User member, PreAuth except) {
        long sum = 0;
        for (ClaimRec r : claims.values()) {
            if (r.holder == member && r.submitted && (r.claim.status() == ClaimStatus.APPROVED || r.claim.status() == ClaimStatus.STP_APPROVED
                    || r.claim.status() == ClaimStatus.SETTLED) && r.claim.assessedMinor() != null) {
                sum += r.claim.assessedMinor();
            }
        }
        for (PreAuth p : preauths.values()) {
            if (p != except && p.member == member) {
                if (p.finalStatus.equals("SETTLED") && p.payableMinor != null) {
                    sum += p.payableMinor;
                } else if (p.status.equals("APPROVED") && p.approvedMinor != null) {
                    sum += p.approvedMinor;
                }
            }
        }
        return sum;
    }

    synchronized Map<String, Object> requestPreauth(User desk, String policyNo, String patientName, String procedure, String estimateRupees, String admissionDate) {
        requireDesk(desk);
        User member = null;
        for (User x : users.values()) {
            if (x.role == AppRole.POLICYHOLDER && x.hospitalDesk == null && policyNo != null && policyNo.strip().equalsIgnoreCase(x.policyNo)) {
                member = x;
            }
        }
        if (member == null) {
            throw ApiException.badRequest("unknown-policy", "no policy with that number; check it against the member's card");
        }
        String name = patientName == null ? "" : patientName.strip();
        String proc = procedure == null ? "" : procedure.strip();
        if (name.length() < 2 || name.length() > 80) {
            throw ApiException.badRequest("invalid-patient", "enter the patient's name (2 to 80 characters)");
        }
        if (proc.length() < 3 || proc.length() > 200) {
            throw ApiException.badRequest("invalid-procedure", "describe the planned treatment (3 to 200 characters)");
        }
        long estimate = rupeesToMinor(estimateRupees);
        LocalDate adm;
        try {
            adm = LocalDate.parse(admissionDate == null ? "" : admissionDate.strip());
        } catch (RuntimeException e) {
            throw ApiException.badRequest("invalid-date", "admission date must look like 2026-12-05");
        }
        LocalDate today = LocalDate.now(clock);
        if (adm.isBefore(today.minusDays(1)) || adm.isAfter(today.plusDays(30))) {
            throw ApiException.badRequest("invalid-date", "a cashless request is for an admission from yesterday up to 30 days ahead");
        }
        Instant now = clock.instant();
        PreAuth p = new PreAuth(String.format(Locale.ROOT, "PA-%d-%05d", today.getYear(), ++preauthCounter), desk.hospitalDesk, desk.email, member, name, proc, estimate,
                adm, now, now.plus(PREAUTH_DECISION_WINDOW));
        // facts for the officer: plain rules, no model
        if (adm.isBefore(member.policyStart)) {
            p.facts.add("WARNING: the admission date is before the cover starts (" + member.policyStart + ").");
        }
        if (!DocChecks.sameWho(name, member.name)) {
            p.facts.add("INFO: the patient (" + name + ") is not the policy member (" + member.name + "). Check that the patient is a covered dependant.");
        }
        long remaining = SUM_INSURED_MINOR - committedMinor(member, p);
        p.facts.add("Sum insured left: " + inr(remaining) + " of " + inr(SUM_INSURED_MINOR) + ".");
        if (estimate > remaining) {
            p.facts.add("WARNING: the estimate (" + inr(estimate) + ") is more than the sum insured left.");
        }
        for (PreAuth o : preauths.values()) {
            if (o.member == member && o.admissionDate.equals(adm) && !o.status.equals("DENIED")) {
                p.facts.add("WARNING: there is already a cashless request for this member for the same admission date (" + o.number + ", from " + o.hospital + ").");
            }
        }
        p.timeline.add(when(now) + ": request received from " + desk.hospitalDesk + ". Decision due by " + when(p.decisionDueAt) + ".");
        preauths.put(p.id, p);
        audit(desk.email, "HOSPITAL_DESK", "PREAUTH_REQUESTED", p.number, p.hospital + ", estimate " + inr(estimate));
        notifyUser(member.email, "Your hospital has asked for cashless treatment to be approved. We will tell you when there is a decision.", null);
        return preauthDeskView(p);
    }

    private String when(Instant t) {
        return t == null ? "" : java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC).format(t) + " UTC";
    }

    private String clockState(Instant due, boolean done, Instant doneAt) {
        if (done) {
            return doneAt != null && doneAt.isAfter(due) ? "LATE" : "ON_TIME";
        }
        Instant now = clock.instant();
        if (now.isAfter(due)) {
            return "BREACHED";
        }
        return Duration.between(now, due).toMinutes() < 15 ? "DUE_SOON" : "OK";
    }

    /** Flags every overdue request once in the audit log. Called whenever a queue is read and every minute by the server. */
    synchronized int sweepPreauthClocks() {
        int n = 0;
        Instant now = clock.instant();
        for (PreAuth p : preauths.values()) {
            boolean decisionOpen = p.status.equals("REQUESTED") || p.status.equals("QUERY");
            if (decisionOpen && now.isAfter(p.decisionDueAt) && !p.decisionBreachLogged) {
                p.decisionBreachLogged = true;
                audit("system", "SYSTEM", "PREAUTH_DECISION_OVERDUE", p.number, "1-hour decision window passed at " + when(p.decisionDueAt));
                n++;
            }
            if (p.finalStatus.equals("REQUESTED") && now.isAfter(p.finalDueAt) && !p.finalBreachLogged) {
                p.finalBreachLogged = true;
                audit("system", "SYSTEM", "PREAUTH_FINAL_OVERDUE", p.number, "3-hour discharge window passed at " + when(p.finalDueAt));
                n++;
            }
        }
        return n;
    }

    private Map<String, Object> preauthBase(PreAuth p) {
        Map<String, Object> m = Json.of("id", p.id, "number", p.number, "hospital", p.hospital, "patient", p.patientName, "procedure", p.procedure,
                "estimateMinor", p.estimateMinor, "admissionDate", p.admissionDate, "requestedAt", p.requestedAt, "decisionDueAt", p.decisionDueAt,
                "status", p.status, "decisionClock", clockState(p.decisionDueAt, !(p.status.equals("REQUESTED") || p.status.equals("QUERY")), p.decidedAt),
                "finalStatus", p.finalStatus);
        if (p.question != null && p.status.equals("QUERY")) {
            m.put("question", p.question);
        }
        if (p.approvedMinor != null) {
            m.put("approvedMinor", p.approvedMinor);
        }
        if (p.finalDueAt != null) {
            m.put("finalDueAt", p.finalDueAt);
            m.put("finalClock", clockState(p.finalDueAt, p.finalStatus.equals("SETTLED"), p.finalAt));
            m.put("finalBillMinor", p.finalBillMinor);
        }
        if (p.payableMinor != null) {
            m.put("payableMinor", p.payableMinor);
        }
        return m;
    }

    /** What a hospital sees: its own request, the decision and the reason given to it. Nothing about checks or risk. */
    private Map<String, Object> preauthDeskView(PreAuth p) {
        Map<String, Object> m = preauthBase(p);
        m.put("policyNumber", p.member.policyNo);
        if (p.remarks != null) {
            m.put("remarks", p.remarks);
        }
        if (p.clause != null) {
            m.put("clause", p.clause);
        }
        if (p.status.equals("DENIED")) {
            m.put("note", "This is a decision on the cashless request only. The patient can still be treated and claim a reimbursement afterwards.");
        }
        m.put("timeline", new ArrayList<>(p.timeline));
        return m;
    }

    private Map<String, Object> preauthStaffView(PreAuth p) {
        Map<String, Object> m = preauthBase(p);
        m.put("policyNumber", p.member.policyNo);
        m.put("member", p.member.name);
        m.put("facts", new ArrayList<>(p.facts));
        m.put("sumInsuredLeftMinor", SUM_INSURED_MINOR - committedMinor(p.member, p));
        m.put("requestedBy", p.requestedBy);
        if (p.remarks != null) {
            m.put("remarks", p.remarks);
        }
        if (p.decidedBy != null) {
            m.put("decidedBy", p.decidedBy);
        }
        m.put("timeline", new ArrayList<>(p.timeline));
        return m;
    }

    synchronized Map<String, Object> deskRequests(User desk) {
        requireDesk(desk);
        sweepPreauthClocks();
        List<Object> out = new ArrayList<>();
        for (PreAuth p : preauths.values()) {
            if (p.hospital.equals(desk.hospitalDesk)) {
                out.add(preauthDeskView(p));
            }
        }
        java.util.Collections.reverse(out);
        return Json.of("items", out);
    }

    synchronized Map<String, Object> deskRequest(User desk, UUID id) {
        return preauthDeskView(deskPreauth(desk, id));
    }

    synchronized Map<String, Object> deskReply(User desk, UUID id, String answer) {
        PreAuth p = deskPreauth(desk, id);
        if (!p.status.equals("QUERY")) {
            throw ApiException.conflict("no-question", "there is no open question on this request");
        }
        String a = answer == null ? "" : answer.strip();
        if (a.length() < 2 || a.length() > 1000) {
            throw ApiException.badRequest("invalid-answer", "write your answer (2 to 1000 characters)");
        }
        p.status = "REQUESTED";
        p.timeline.add(when(clock.instant()) + ": hospital answered: " + a);
        audit(desk.email, "HOSPITAL_DESK", "PREAUTH_ANSWERED", p.number, null);
        return preauthDeskView(p);
    }

    synchronized Map<String, Object> deskDischarge(User desk, UUID id, String finalBillRupees) {
        PreAuth p = deskPreauth(desk, id);
        if (!p.status.equals("APPROVED")) {
            throw ApiException.conflict("not-approved", "a final bill can only be sent for a request that was approved");
        }
        if (!p.finalStatus.equals("NONE")) {
            throw ApiException.conflict("already-sent", "the discharge request has already been sent");
        }
        long bill = rupeesToMinor(finalBillRupees);
        Instant now = clock.instant();
        p.finalBillMinor = bill;
        p.dischargeRequestedAt = now;
        p.finalDueAt = now.plus(PREAUTH_DISCHARGE_WINDOW);
        p.finalStatus = "REQUESTED";
        p.timeline.add(when(now) + ": discharge requested with a final bill of " + inr(bill) + ". Final authorisation due by " + when(p.finalDueAt) + ".");
        audit(desk.email, "HOSPITAL_DESK", "PREAUTH_DISCHARGE_REQUESTED", p.number, "final bill " + inr(bill));
        return preauthDeskView(p);
    }

    synchronized Map<String, Object> preauthQueue(User u) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        sweepPreauthClocks();
        List<PreAuth> open = new ArrayList<>();
        for (PreAuth p : preauths.values()) {
            if (p.status.equals("REQUESTED") || p.status.equals("QUERY") || p.finalStatus.equals("REQUESTED")) {
                open.add(p);
            }
        }
        open.sort(java.util.Comparator.comparing((PreAuth p) -> p.finalStatus.equals("REQUESTED") && p.finalDueAt != null && p.finalDueAt.isBefore(p.decisionDueAt)
                ? p.finalDueAt : (p.status.equals("REQUESTED") || p.status.equals("QUERY")) ? p.decisionDueAt : p.finalDueAt));
        List<Object> out = new ArrayList<>();
        for (PreAuth p : open) {
            out.add(preauthStaffView(p));
        }
        return Json.of("items", out);
    }

    synchronized Map<String, Object> preauthFor(User u, UUID id) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        return preauthStaffView(anyPreauth(id));
    }

    private void requireOpenDecision(PreAuth p) {
        if (!(p.status.equals("REQUESTED") || p.status.equals("QUERY"))) {
            throw ApiException.conflict("already-decided", "this request already has a decision (" + p.status + ")");
        }
    }

    synchronized Map<String, Object> preauthAsk(User u, UUID id, String message) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        PreAuth p = anyPreauth(id);
        requireOpenDecision(p);
        String q = message == null ? "" : message.strip();
        if (q.length() < 5 || q.length() > 1000) {
            throw ApiException.badRequest("invalid-question", "write the question (5 to 1000 characters)");
        }
        p.status = "QUERY";
        p.question = q;
        p.timeline.add(when(clock.instant()) + ": officer asked the hospital: " + q + " (the 1-hour clock keeps running).");
        audit(u.email, u.role.name(), "PREAUTH_QUESTION", p.number, null);
        return preauthStaffView(p);
    }

    private void authority(User u, long minor) {
        long limit = u.role == AppRole.ADMIN ? cfg.managerMaxMinor() : cfg.assessorMaxMinor();
        if (minor > limit) {
            throw ApiException.forbidden("an amount above " + inr(limit) + " needs a manager's approval");
        }
    }

    synchronized Map<String, Object> preauthApprove(User u, UUID id, String amountRupees, String remarks) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        PreAuth p = anyPreauth(id);
        requireOpenDecision(p);
        long amt = rupeesToMinor(amountRupees);
        long remaining = SUM_INSURED_MINOR - committedMinor(p.member, p);
        if (amt > p.estimateMinor) {
            throw ApiException.badRequest("above-estimate", "the authorised amount cannot be more than the hospital's estimate (" + inr(p.estimateMinor) + ")");
        }
        if (amt > remaining) {
            throw ApiException.badRequest("above-cover", "the authorised amount cannot be more than the sum insured left (" + inr(remaining) + ")");
        }
        authority(u, amt);
        String r = remarks == null ? "" : remarks.strip();
        if (r.length() < 10) {
            throw ApiException.badRequest("remarks-required", "write your remarks (at least 10 characters)");
        }
        Instant now = clock.instant();
        p.status = "APPROVED";
        p.approvedMinor = amt;
        p.remarks = r;
        p.decidedBy = u.email;
        p.decidedAt = now;
        p.question = null;
        p.timeline.add(when(now) + ": cashless treatment approved up to " + inr(amt) + ".");
        audit(u.email, u.role.name(), "PREAUTH_APPROVED", p.number, "up to " + inr(amt));
        notifyUser(p.member.email, "Cashless treatment at " + p.hospital + " has been approved.", null);
        return preauthStaffView(p);
    }

    synchronized Map<String, Object> preauthDeny(User u, UUID id, String clause, String remarks) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        PreAuth p = anyPreauth(id);
        requireOpenDecision(p);
        String c = clause == null ? "" : clause.strip();
        String r = remarks == null ? "" : remarks.strip();
        if (c.isEmpty()) {
            throw ApiException.badRequest("clause-required", "name the policy clause that applies");
        }
        if (r.length() < 10) {
            throw ApiException.badRequest("remarks-required", "write your reasons (at least 10 characters)");
        }
        Instant now = clock.instant();
        p.status = "DENIED";
        p.clause = c;
        p.remarks = r;
        p.decidedBy = u.email;
        p.decidedAt = now;
        p.question = null;
        p.timeline.add(when(now) + ": cashless request not approved (clause " + c + "). The patient can still be treated and claim a reimbursement.");
        audit(u.email, u.role.name(), "PREAUTH_DENIED", p.number, "clause " + c);
        notifyUser(p.member.email, "Cashless treatment was not approved at this stage. You can still be treated and claim a reimbursement afterwards; the reasons are in your app.", null);
        return preauthStaffView(p);
    }

    synchronized Map<String, Object> preauthFinal(User u, UUID id, String payableRupees, String remarks) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        PreAuth p = anyPreauth(id);
        if (!p.finalStatus.equals("REQUESTED")) {
            throw ApiException.conflict("no-discharge", "no discharge request is waiting on this one");
        }
        long amt = rupeesToMinor(payableRupees);
        long ceiling = Math.min(p.finalBillMinor, SUM_INSURED_MINOR - committedMinor(p.member, p));
        if (amt > ceiling) {
            throw ApiException.badRequest("above-ceiling", "the payable amount cannot be more than the final bill or the sum insured left (" + inr(ceiling) + ")");
        }
        authority(u, amt);
        String r = remarks == null ? "" : remarks.strip();
        if (r.length() < 10) {
            throw ApiException.badRequest("remarks-required", "write your remarks (at least 10 characters)");
        }
        if (amt > p.approvedMinor && u.email.equals(p.decidedBy)) {
            throw ApiException.conflict("four-eyes", "an increase over the original authorisation must be approved by a different person");
        }
        Instant now = clock.instant();
        p.finalStatus = "SETTLED";
        p.payableMinor = amt;
        p.finalBy = u.email;
        p.finalAt = now;
        p.timeline.add(when(now) + ": final authorisation: " + inr(amt) + " payable to the hospital.");
        audit(u.email, u.role.name(), "PREAUTH_FINAL", p.number, inr(amt) + " payable");
        notifyUser(p.member.email, "Your hospital stay has been settled with the hospital directly.", null);
        return preauthStaffView(p);
    }

    synchronized Map<String, Object> myPreauths(User u) {
        requireRole(u, AppRole.POLICYHOLDER);
        List<Object> out = new ArrayList<>();
        for (PreAuth p : preauths.values()) {
            if (p.member == u) {
                Map<String, Object> m = Json.of("number", p.number, "hospital", p.hospital, "procedure", p.procedure, "admissionDate", p.admissionDate,
                        "status", switch (p.status) {
                            case "APPROVED" -> p.finalStatus.equals("SETTLED") ? "Settled with the hospital" : "Approved";
                            case "DENIED" -> "Not approved (you can still claim a reimbursement)";
                            case "QUERY" -> "With us, we asked the hospital a question";
                            default -> "With us";
                        });
                if (p.approvedMinor != null) {
                    m.put("approvedMinor", p.approvedMinor);
                }
                if (p.status.equals("DENIED") && p.remarks != null) {
                    m.put("reason", p.remarks);
                    m.put("clause", p.clause);
                }
                out.add(m);
            }
        }
        return Json.of("items", out);
    }

    // ------------------------------------------------------------------------------- members: invitations and HR view

    private static final String CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // no 0/O, 1/I/L
    private static final Duration INVITE_TTL = Duration.ofDays(14);
    private static final int MAX_INVITE_ATTEMPTS = 5;
    private static final int MAX_MEMBER_ROWS = 2000;
    private final Map<String, Invite> invites = new LinkedHashMap<>();
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    void requireHrAccess(User u) {
        requireHr(u);
    }

    private void requireHr(User u) {
        if (u.role != AppRole.POLICYHOLDER || !u.hr) {
            throw ApiException.forbidden("only your company's HR administrator can do this");
        }
    }

    private static String codeHash(String email, String code) {
        return Sha256.hex((email + ":" + code.replace("-", "").toUpperCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
    }

    private String newCode() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            if (i == 5) {
                b.append('-');
            }
            b.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        }
        return b.toString();
    }

    /** Reads a member list (CSV: email,name) and invites each person. The codes are returned once, for HR to pass on. */
    synchronized Map<String, Object> importMembers(User hr, String csv) {
        requireHr(hr);
        if (csv == null || csv.isBlank()) {
            throw ApiException.badRequest("empty-list", "the member list is empty");
        }
        String[] lines = csv.replace("\r", "").split("\n");
        long nonEmpty = java.util.Arrays.stream(lines).filter(l -> !l.isBlank()).count();
        String firstLine = java.util.Arrays.stream(lines).filter(l -> !l.isBlank()).findFirst().orElse("").strip().toLowerCase(Locale.ROOT);
        if (firstLine.startsWith("email")) {
            nonEmpty--;
        }
        if (nonEmpty > MAX_MEMBER_ROWS) { // all or nothing: a list that is too long invites nobody
            throw ApiException.badRequest("too-many-rows", "a member list can have at most " + MAX_MEMBER_ROWS + " people at a time");
        }
        Instant now = clock.instant();
        List<Object> rows = new ArrayList<>();
        int invited = 0;
        int skipped = 0;
        int count = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty()) {
                continue;
            }
            if (i == 0 && line.toLowerCase(Locale.ROOT).startsWith("email")) {
                continue;
            }
            if (++count > MAX_MEMBER_ROWS) {
                throw ApiException.badRequest("too-many-rows", "a member list can have at most " + MAX_MEMBER_ROWS + " people at a time");
            }
            String[] f = line.split(",", 2);
            String email = Emails.normalise(f[0].strip().replace("\"", "")).orElse(null);
            String name = f.length > 1 ? f[1].strip().replace("\"", "") : "";
            if (name.startsWith(",") || name.contains(",")) {
                name = name.split(",")[0].strip();
            }
            if (email == null) {
                rows.add(Json.of("row", i + 1, "email", f[0].strip().length() > 80 ? f[0].strip().substring(0, 80) : f[0].strip(), "status", "invalid", "message", "not an e-mail address"));
                skipped++;
                continue;
            }
            if (name.length() < 2 || name.length() > 80) {
                rows.add(Json.of("row", i + 1, "email", email, "status", "invalid", "message", "name must be 2 to 80 characters"));
                skipped++;
                continue;
            }
            if (!seen.add(email)) {
                rows.add(Json.of("row", i + 1, "email", email, "status", "duplicate", "message", "listed twice in this file"));
                skipped++;
                continue;
            }
            if (users.containsKey(email)) {
                rows.add(Json.of("row", i + 1, "email", email, "status", "already-active", "message", "already has an account"));
                skipped++;
                continue;
            }
            String code = newCode();
            Invite old = invites.get(email);
            invites.put(email, new Invite(email, name, hr.company, codeHash(email, code), now, now.plus(INVITE_TTL), hr.email));
            rows.add(Json.of("row", i + 1, "email", email, "name", name, "status", old == null ? "invited" : "re-invited", "code", code));
            invited++;
        }
        audit(hr.email, "POLICYHOLDER", "MEMBERS_IMPORTED", null, invited + " invited, " + skipped + " skipped");
        return Json.of("invited", invited, "skipped", skipped, "rows", rows, "expiresInDays", INVITE_TTL.toDays(),
                "note", "Codes are shown once. Pass each code to its person; it works once with their e-mail address.");
    }

    /** First sign-in for a person on the member list: e-mail plus the one-time code, then they choose a password. */
    synchronized User activate(String email, String code, String password) {
        String norm = Emails.normalise(email).orElse("");
        Invite inv = invites.get(norm);
        String c = code == null ? "" : code;
        if (inv == null || c.isBlank()) {
            Passwords.matches("x", DUMMY_HASH); // the same work whether or not the invitation exists
            throw ApiException.badRequest("invalid-invitation", "that e-mail and code do not match an open invitation");
        }
        Instant now = clock.instant();
        if (inv.used || now.isAfter(inv.expires)) {
            throw ApiException.badRequest("invalid-invitation", "that e-mail and code do not match an open invitation");
        }
        if (inv.attempts >= MAX_INVITE_ATTEMPTS) {
            throw new ApiException(429, "invitation-locked", "too many wrong codes; ask HR to send a new invitation");
        }
        boolean match = java.security.MessageDigest.isEqual(codeHash(norm, c).getBytes(StandardCharsets.UTF_8), inv.codeHash.getBytes(StandardCharsets.UTF_8));
        if (!match) {
            inv.attempts++;
            audit(norm, "POLICYHOLDER", "INVITE_WRONG_CODE", null, "attempt " + inv.attempts);
            throw ApiException.badRequest("invalid-invitation", "that e-mail and code do not match an open invitation");
        }
        List<String> problems = PasswordPolicy.problems(password, norm);
        if (!problems.isEmpty()) {
            throw ApiException.badRequest("weak-password", "password " + String.join("; ", problems));
        }
        if (users.containsKey(norm)) {
            throw ApiException.conflict("email-taken", "an account with that e-mail already exists");
        }
        User u = new User(norm, inv.name, AppRole.POLICYHOLDER, Passwords.hash(password));
        u.company = inv.company;
        issuePolicy(u);
        users.put(norm, u);
        inv.used = true;
        audit(norm, "POLICYHOLDER", "ACTIVATED", null, "policy " + u.policyNo + ", invited by " + inv.invitedBy);
        return u;
    }

    synchronized Map<String, Object> memberList(User hr) {
        requireHr(hr);
        Instant now = clock.instant();
        List<Object> rows = new ArrayList<>();
        for (Invite i : invites.values()) {
            if (!i.company.equals(hr.company)) {
                continue;
            }
            String status = i.used ? "active" : now.isAfter(i.expires) ? "expired" : i.attempts >= MAX_INVITE_ATTEMPTS ? "locked" : "invited";
            rows.add(Json.of("email", i.email, "name", i.name, "status", status, "invitedAt", i.createdAt, "expires", i.expires));
        }
        return Json.of("members", rows);
    }

    /** Group-level numbers for an employer. No names against claims, no documents, no amounts per person, nothing about review or risk. */
    synchronized Map<String, Object> hrOverview(User hr) {
        requireHr(hr);
        Instant now = clock.instant();
        int invited = 0;
        int active = 0;
        int expired = 0;
        for (Invite i : invites.values()) {
            if (!i.company.equals(hr.company)) {
                continue;
            }
            if (i.used) {
                active++;
            } else if (now.isAfter(i.expires)) {
                expired++;
            } else {
                invited++;
            }
        }
        int members = 0;
        for (User u : users.values()) {
            if (u.role == AppRole.POLICYHOLDER && hr.company.equals(u.company)) {
                members++;
            }
        }
        List<ClaimRec> mine = new ArrayList<>();
        for (ClaimRec r : claims.values()) {
            if (r.submitted && hr.company.equals(r.holder.company)) {
                mine.add(r);
            }
        }
        Map<String, Object> m = Json.of("company", hr.company, "members", members, "invitationsOpen", invited, "invitationsActivated", active,
                "invitationsExpired", expired, "claimsSubmitted", mine.size());
        if (mine.size() < 5) {
            m.put("breakdownHidden", true);
            m.put("breakdownNote", "Fewer than 5 claims: details are hidden so no individual can be identified.");
            return m;
        }
        Map<String, Integer> byStage = new java.util.TreeMap<>();
        long decided = 0;
        long totalHours = 0;
        for (ClaimRec r : mine) {
            String stage = switch (r.claim.status()) {
                case SETTLED -> "Paid";
                case REJECTED -> "Not payable";
                case APPROVED, STP_APPROVED -> "Approved";
                case NEEDS_INFORMATION -> "Waiting for the member";
                default -> "In review";
            };
            byStage.merge(stage, 1, Integer::sum);
            if (r.decidedAt != null && r.submittedAt != null) {
                decided++;
                totalHours += Duration.between(r.submittedAt, r.decidedAt).toHours();
            }
        }
        m.put("byStage", byStage);
        m.put("averageHoursToDecision", decided == 0 ? null : (Object) (totalHours / decided));
        m.put("decisionsCount", decided);
        return m;
    }

    Map<String, Object> userView(User u) {
        Map<String, Object> m = Json.of("email", u.email, "name", u.name, "role", u.role.name());
        if (u.role == AppRole.POLICYHOLDER) {
            m.put("hr", u.hr);
            m.put("hospital", u.hospitalDesk);
            if (u.hospitalDesk != null) {
                return m;
            }
            m.put("preferences", preferencesView(u));
            m.put("policy", Json.of("number", u.policyNo, "start", u.policyStart, "sumInsuredMinor", SUM_INSURED_MINOR,
                    "deductibleMinor", COVERAGE.deductibleMinor(), "coverage", COVERAGE.name(),
                    "employer", "Acme Corp (corporate group health)"));
        }
        return m;
    }

    // ------------------------------------------------------------------------------- claimant: draft + docs

    synchronized Map<String, Object> createClaim(User u, String hospital, String treatmentDate, String claimedRupees,
                                                 String description) {
        requireRole(u, AppRole.POLICYHOLDER);
        String h = hospital == null ? "" : hospital.strip();
        if (h.length() < 2 || h.length() > 120) {
            throw ApiException.badRequest("invalid-hospital", "enter the hospital's name (2 to 120 characters)");
        }
        LocalDate date;
        try {
            date = LocalDate.parse(treatmentDate == null ? "" : treatmentDate.strip());
        } catch (RuntimeException e) {
            throw ApiException.badRequest("invalid-date", "enter the admission date as YYYY-MM-DD");
        }
        LocalDate today = LocalDate.now(clock);
        if (date.isAfter(today)) {
            throw ApiException.badRequest("future-date", "the treatment date cannot be in the future");
        }
        if (date.isBefore(u.policyStart)) {
            throw ApiException.badRequest("before-cover", "the treatment date is before your cover started on " + u.policyStart);
        }
        long minor = rupeesToMinor(claimedRupees);
        String d = description == null ? "" : description.strip();
        if (d.length() > 1000) {
            throw ApiException.badRequest("invalid-description", "keep the description under 1000 characters");
        }
        ClaimRec rec = new ClaimRec(String.format(Locale.ROOT, "CLM-%d-%06d", today.getYear(), ++claimCounter), u, h, d,
                date, minor, clock.instant());
        claims.put(rec.id, rec);
        audit(u.email, u.role.name(), "CLAIM_DRAFTED", rec.number, "claimed " + minor + " minor units");
        return claimantView(rec);
    }

    /** Lets the API check who is asking before it looks at the request body, so a refused person learns nothing about it. */
    void requireOfficer(User u) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
    }

    private static long rupeesToMinor(String raw) {
        try {
            String clean = (raw == null ? "" : raw).replace('\u20B9', ' ').replace(",", "").strip()
                    .replaceFirst("(?i)^(rs\\.?|inr)\\s*", "").replaceAll("\\s+", "");
            if (!clean.matches("\\d{1,10}(\\.\\d{1,2})?")) {
                throw new NumberFormatException();
            }
            BigDecimal v = new BigDecimal(clean);
            if (v.signum() <= 0 || v.compareTo(new BigDecimal("1000000000")) > 0) {
                throw new NumberFormatException();
            }
            return v.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw ApiException.badRequest("invalid-amount", "enter the amount claimed in rupees, more than 0");
        }
    }

    /** A file that passed the safety checks and has been turned into text, before it belongs to any claim. */
    record Prepared(String fileName, String contentType, String sha256, byte[] bytes, String text, boolean readable) {
    }

    /** A prepared file plus the machine's reading of it. Used by the assistant to fill in a claim from documents. */
    record Preview(Prepared file, ExtractionAgent.Outcome outcome) {
        Extraction extraction() {
            return outcome == null ? null : outcome.extraction();
        }
    }

    private Prepared prepare(String fileName, String declaredType, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw ApiException.badRequest("empty-file", "that file is empty");
        }
        if (bytes.length > MAX_UPLOAD) {
            throw new ApiException(413, "too-large", "files can be at most 5 MB");
        }
        String ctype = declaredType == null ? "" : declaredType.split(";")[0].strip().toLowerCase(Locale.ROOT);
        String text;
        if (ctype.equals("text/plain")) {
            if (!cfg.allowPlainText()) {
                throw ApiException.unprocessable("unsupported-type", "upload a PDF, PNG or JPEG");
            }
            text = decodeUtf8(bytes);
        } else {
            FileSignature.Check chk = FileSignature.check(ctype, Arrays.copyOf(bytes, Math.min(bytes.length, 16)));
            if (!chk.ok()) {
                throw ApiException.unprocessable(
                        chk.verdict() == FileSignature.Verdict.MISMATCH ? "type-mismatch" : "unsupported-type",
                        chk.message());
            }
            text = chk.detected() == FileSignature.PDF ? PdfText.extract(bytes) : "";
        }
        return new Prepared(cleanName(fileName), ctype, Sha256.hex(bytes), bytes, text, !text.isBlank());
    }

    private ExtractionAgent.Outcome read(Prepared p) {
        return p.readable() ? new ExtractionAgent(llm, 2, 20_000, true, clock).extract(p.text(), null) : null;
    }

    /** Checks and reads a file without attaching it to anything (nothing is stored, nothing is audited). */
    Preview preview(User u, String fileName, String declaredType, byte[] bytes) {
        requireRole(u, AppRole.POLICYHOLDER);
        Prepared p = prepare(fileName, declaredType, bytes);
        return new Preview(p, read(p));
    }

    synchronized Map<String, Object> upload(User u, UUID claimId, String fileName, String declaredType, byte[] bytes) {
        ClaimRec rec = ownClaim(u, claimId);
        if (rec.submitted && rec.claim.status() != ClaimStatus.NEEDS_INFORMATION) {
            throw ApiException.conflict("not-accepting",
                    "documents can be added before you submit, or when we ask for more information");
        }
        Prepared p = prepare(fileName, declaredType, bytes);
        for (Doc d : rec.docs) {
            if (d.sha256.equals(p.sha256())) {
                throw ApiException.conflict("duplicate-in-claim", "you already added this exact file to this claim");
            }
        }
        Doc doc = new Doc(p.fileName(), p.contentType(), p.sha256(), p.bytes(), p.text(), p.readable(), read(p),
                clock.instant(), u.email);
        rec.docs.add(doc);
        audit(u.email, u.role.name(), "DOCUMENT_UPLOADED", rec.number,
                doc.fileName + " sha256:" + p.sha256().substring(0, 12) + (p.readable() ? "" : " (no readable text)"));
        event(rec, "DOCUMENT", "Document received: " + doc.fileName,
                "document uploaded: " + doc.fileName + (p.readable() ? "" : " (not machine-readable)"), u.email);
        return Json.of("document", docView(doc, false), "checklist", checklist(rec));
    }

    /** Lets a claimant correct the amount on a draft they have not submitted yet. */
    synchronized Map<String, Object> amendAmount(User u, UUID claimId, String rupees) {
        ClaimRec rec = ownClaim(u, claimId);
        if (rec.submitted) {
            throw ApiException.conflict("already-submitted", "this claim has already been submitted");
        }
        long minor = rupeesToMinor(rupees);
        long was = rec.claimedMinor;
        rec.claimedMinor = minor;
        audit(u.email, u.role.name(), "CLAIM_AMOUNT_CHANGED", rec.number, "from " + was + " to " + minor + " minor units");
        return claimantView(rec);
    }

    private static String decodeUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                    .replace("\u0000", "");
        } catch (CharacterCodingException e) {
            throw ApiException.unprocessable("unsupported-type", "that text file is not valid UTF-8");
        }
    }

    private static String cleanName(String raw) {
        String n = raw == null ? "document" : raw.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._() \\-]", "_").strip();
        if (n.isEmpty() || n.startsWith(".")) {
            n = "document";
        }
        return n.length() > 120 ? n.substring(0, 120) : n;
    }

    synchronized Map<String, Object> submit(User u, UUID claimId) {
        ClaimRec rec = ownClaim(u, claimId);
        if (rec.submitted) {
            throw ApiException.conflict("already-submitted", "this claim has already been submitted");
        }
        List<String> missing = missingLabels(rec);
        if (!missing.isEmpty()) {
            rec.refusedSubmits++;
            throw ApiException.unprocessable("documents-missing",
                    "before you submit, add: " + String.join(" and ", missing));
        }
        Instant now = clock.instant();
        rec.submitted = true;
        rec.submittedAt = now;
        Claim fnol = new Claim(rec.id, rec.number, u.policyId, COVERAGE.code(), 1L,
                rec.treatmentDate.atStartOfDay(ZoneOffset.UTC).toInstant(), now, rec.claimedMinor, 0L, null, null,
                ClaimStatus.FNOL, null, List.of(), null, List.of(), null, null, rec.description,
                RULES.documentsRequired(), u.email, null, null, 0L);
        rec.history.add(new Transition(ClaimStatus.FNOL, ClaimStatus.FNOL, u.email, "claim submitted", now));
        rec.claim = fnol.startTriage();
        rec.history.add(new Transition(ClaimStatus.FNOL, ClaimStatus.TRIAGE, "system", "triage started", now));
        audit(u.email, u.role.name(), "CLAIM_SUBMITTED", rec.number, rec.docs.size() + " documents");
        event(rec, "SUBMITTED", "Claim received. We are reading your documents.", "claim submitted", u.email);
        notifyUser(u.email, "We received claim " + rec.number + " and have started reading your documents.", rec.number);
        triageAndRoute(rec, now);
        return claimantView(rec);
    }

    synchronized Map<String, Object> provideInfo(User u, UUID claimId, String answer) {
        ClaimRec rec = ownClaim(u, claimId);
        String a = answer == null ? "" : answer.strip();
        if (a.length() < 2 || a.length() > 1000) {
            throw ApiException.badRequest("invalid-answer", "write your answer (up to 1000 characters)");
        }
        ClaimStatus before = rec.claim == null ? null : rec.claim.status();
        if (before != ClaimStatus.NEEDS_INFORMATION) {
            throw ApiException.conflict("not-waiting", "we have not asked you for anything on this claim");
        }
        Instant now = clock.instant();
        InfoRequest open = openRequest(rec);
        if (open != null) {
            open.answer = a;
            open.answeredAt = now;
        }
        rec.claim = rec.claim.informationProvided();
        rec.history.add(new Transition(before, rec.claim.status(), u.email, "information provided", now));
        audit(u.email, u.role.name(), "INFORMATION_PROVIDED", rec.number, "answer of " + a.length() + " characters");
        event(rec, "INFO_PROVIDED", "You sent the information we asked for. Thank you.", "claimant answered: " + a, u.email);
        refreshAnalysis(rec, now);
        maybeEscalateToInvestigation(rec, now, "after the new information");
        if (rec.assignedOfficer != null) {
            notifyUser(rec.assignedOfficer, "Claim " + rec.number + ": the claimant answered your request.", rec.number);
        }
        return claimantView(rec);
    }

    private InfoRequest openRequest(ClaimRec rec) {
        for (int i = rec.infoRequests.size() - 1; i >= 0; i--) {
            if (rec.infoRequests.get(i).answeredAt == null) {
                return rec.infoRequests.get(i);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------ the pipeline

    private void triageAndRoute(ClaimRec rec, Instant now) {
        refreshAnalysis(rec, now);
        FraudEngine.Evaluation ev = rec.eval;
        FraudScore fs = fraudScore(ev);
        long priorInWindow = priorClaims(rec).stream()
                .filter(p -> !p.reportedAt().isBefore(now.minus(Duration.ofDays(RULES.priorClaimWindowDays())))).count();
        Triage.Facts f = new Triage.Facts(rec.claimedMinor, COVERAGE.cappedAt(SUM_INSURED_MINOR), rec.claim.lossAt(),
                now, rec.holder.policyStart.atStartOfDay(ZoneOffset.UTC).toInstant(), priorInWindow, rec.docs.size(), fs);
        TriageResult triage = Triage.decide(f, RULES);
        // The one place that decides who handles a claim. A score routes; it never rejects.
        TriageResult routed = RoutingPolicy.apply(triage, rec.band, ev.score(), cfg.stpEnabled());
        rec.routingReasons = routed.reasons();
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.triaged(routed, fs, now);
        rec.history.add(new Transition(before, rec.claim.status(), "system",
                String.join("; ", routed.reasons()), now));
        audit("system", "SYSTEM", "TRIAGED", rec.number, "risk " + ev.score() + " " + rec.band + " -> "
                + rec.claim.status() + "; " + String.join("; ", routed.reasons()));
        if (rec.claim.status() == ClaimStatus.STP_APPROVED) {
            event(rec, "APPROVED", "Your claim is approved and payment is being arranged.",
                    "automatic approval (the straight-through switch is on)", "system");
            notifyUser(rec.holder.email, "Claim " + rec.number + " is approved.", rec.number);
            return;
        }
        event(rec, "REVIEW", "A claims officer is reviewing your claim.",
                "routed: " + String.join("; ", routed.reasons()), "system");
        if (routed.investigate()) {
            investigate(rec, now, "high fraud risk at submission");
        } else {
            assignOfficer(rec);
        }
    }

    private static FraudScore fraudScore(FraudEngine.Evaluation ev) {
        return new FraudScore(ev.score() / 100.0,
                ev.signals().stream().map(FraudSignal::explanation).collect(Collectors.toList()));
    }

    private void investigate(ClaimRec rec, Instant now, String why) {
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.investigate();
        rec.history.add(new Transition(before, ClaimStatus.INVESTIGATION, "system", why, now));
        audit("system", "SYSTEM", "INVESTIGATION_OPENED", rec.number, why);
        event(rec, "INVESTIGATION", null, "moved to the fraud investigation queue: " + why, "system");
        assignInvestigator(rec);
    }

    private void maybeEscalateToInvestigation(ClaimRec rec, Instant now, String when) {
        if (rec.band == RoutingPolicy.Band.HIGH && rec.claim.status() == ClaimStatus.ASSESSMENT) {
            investigate(rec, now, "risk rose to HIGH " + when);
        }
    }

    /** Re-reads the documents, rebuilds the facts, and re-runs the fraud rules and the discrepancy checks. */
    private void refreshAnalysis(ClaimRec rec, Instant now) {
        rec.eval = engine.evaluate(facts(rec, now), ruleSet, now);
        rec.band = RoutingPolicy.Band.valueOf(rec.eval.level().name());
        List<DiscrepancyChecker.Read> reads = reads(rec);
        rec.discrepancies = new DiscrepancyChecker(5.0, 45).check(
                new DiscrepancyChecker.ClaimForm(rec.claimedMinor, rec.treatmentDate), reads, seenInvoices(rec));
        rec.docFindings = documentFindings(rec);
        if (rec.band == RoutingPolicy.Band.LOW && rec.docFindings.stream().anyMatch(f -> f.severity() == DocChecks.Sev.WARNING)) {
            rec.band = RoutingPolicy.Band.MEDIUM; // a document warning means a person reads it; it never blocks or rejects
        }
        rec.summary = new ClaimSummarizer(llm).summarize(rec.number, rec.claimedMinor, reads, rec.discrepancies).text();
    }

    /** Checks on the files and on how the documents agree with each other. For staff only. */
    private List<DocChecks.Finding> documentFindings(ClaimRec rec) {
        List<DocChecks.Finding> out = new ArrayList<>();
        Extraction bill = null;
        Extraction discharge = null;
        for (Doc d : rec.docs) {
            Extraction e = d.effective();
            if (e != null && e.type() == DocumentType.MEDICAL_BILL && bill == null) {
                bill = e;
            }
            if (e != null && e.type() == DocumentType.DISCHARGE_SUMMARY && discharge == null) {
                discharge = e;
            }
        }
        LocalDate billDate = bill == null ? null : bill.billDate();
        for (Doc d : rec.docs) {
            Extraction e = d.effective();
            for (DocChecks.Finding f : DocChecks.fileProperties(d.bytes, d.contentType, billDate)) {
                out.add(new DocChecks.Finding(f.code(), f.severity(), d.fileName + ": " + f.message()));
            }
            if (e != null && e.type() == DocumentType.MEDICAL_BILL && d.readable) {
                for (DocChecks.Finding f : DocChecks.arithmetic(d.text)) {
                    out.add(f);
                }
            }
        }
        if (bill != null && discharge != null) {
            if (!DocChecks.sameWho(bill.patientName(), discharge.patientName())) {
                out.add(new DocChecks.Finding("PATIENT_MISMATCH", DocChecks.Sev.WARNING, "The bill is for \"" + bill.patientName()
                        + "\" but the discharge summary is for \"" + discharge.patientName() + "\"."));
            }
            if (!DocChecks.sameHospital(bill.hospitalName(), discharge.hospitalName())) {
                out.add(new DocChecks.Finding("HOSPITAL_MISMATCH", DocChecks.Sev.WARNING, "The bill is from \"" + bill.hospitalName()
                        + "\" but the discharge summary is from \"" + discharge.hospitalName() + "\"."));
            }
        }
        if (bill != null && rec.hospital != null && !DocChecks.sameHospital(bill.hospitalName(), rec.hospital)) {
            out.add(new DocChecks.Finding("HOSPITAL_MISMATCH", DocChecks.Sev.WARNING, "The claim names \"" + rec.hospital + "\" but the bill is from \""
                    + bill.hospitalName() + "\"."));
        }
        if (bill != null && bill.patientName() != null && !DocChecks.sameWho(bill.patientName(), rec.holder.name)) {
            out.add(new DocChecks.Finding("PATIENT_NOT_MEMBER", DocChecks.Sev.INFO, "The patient on the bill (\"" + bill.patientName()
                    + "\") is not the policy member (\"" + rec.holder.name + "\"). Check that the patient is a covered dependant."));
        }
        // similarity with documents already filed on other claims
        List<DocChecks.Fingerprint> others = new ArrayList<>();
        for (ClaimRec other : claims.values()) {
            if (other == rec || !other.submitted) {
                continue;
            }
            for (Doc od : other.docs) {
                od.ensureFingerprint();
                Extraction oe = od.effective();
                others.add(new DocChecks.Fingerprint(other.number, od.fileName, od.imgHash == null ? 0 : od.imgHash, od.imgHash != null,
                        od.shingles, oe == null ? null : oe.invoiceNumber(), oe == null ? null : oe.patientName(), oe == null ? null : oe.totalAmountMinor()));
            }
        }
        if (!others.isEmpty()) {
            for (Doc d : rec.docs) {
                d.ensureFingerprint();
                Extraction e = d.effective();
                out.addAll(DocChecks.similarTo(new DocChecks.Fingerprint(rec.number, d.fileName, d.imgHash == null ? 0 : d.imgHash, d.imgHash != null,
                        d.shingles, e == null ? null : e.invoiceNumber(), e == null ? null : e.patientName(), e == null ? null : e.totalAmountMinor()), others));
            }
        }
        // each message once
        List<DocChecks.Finding> unique = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (DocChecks.Finding f : out) {
            if (seen.add(f.message())) {
                unique.add(f);
            }
        }
        return unique;
    }

    private List<DiscrepancyChecker.Read> reads(ClaimRec rec) {
        List<DiscrepancyChecker.Read> out = new ArrayList<>();
        for (Doc d : rec.docs) {
            out.add(new DiscrepancyChecker.Read(d.id, d.fileName, d.effective(),
                    d.outcome == null ? List.of() : d.outcome.guardFindings()));
        }
        return out;
    }

    private List<DiscrepancyChecker.SeenInvoice> seenInvoices(ClaimRec rec) {
        List<DiscrepancyChecker.SeenInvoice> out = new ArrayList<>();
        for (ClaimRec other : claims.values()) {
            if (other == rec || !other.submitted) {
                continue;
            }
            for (Doc d : other.docs) {
                Extraction e = d.effective();
                if (e != null && e.type() == DocumentType.MEDICAL_BILL && e.invoiceNumber() != null) {
                    out.add(new DiscrepancyChecker.SeenInvoice(e.invoiceNumber(), e.hospitalName(), other.number));
                }
            }
        }
        return out;
    }

    private ClaimFacts facts(ClaimRec rec, Instant now) {
        List<ClaimFacts.DocumentFact> docs = new ArrayList<>();
        List<ClaimFacts.InvoiceFact> invoices = new ArrayList<>();
        for (Doc d : rec.docs) {
            List<ClaimFacts.ClaimRef> same = new ArrayList<>();
            for (ClaimRec other : claims.values()) {
                if (other == rec || !other.submitted) {
                    continue;
                }
                if (other.docs.stream().anyMatch(o -> o.sha256.equals(d.sha256))) {
                    same.add(new ClaimFacts.ClaimRef(other.id, other.number));
                }
            }
            docs.add(new ClaimFacts.DocumentFact(d.id, d.fileName, d.sha256, same));
            Extraction e = d.effective();
            if (e != null && e.type() == DocumentType.MEDICAL_BILL) {
                List<ClaimFacts.ClaimRef> sameInvoice = new ArrayList<>();
                for (ClaimRec other : claims.values()) {
                    if (other == rec || !other.submitted) {
                        continue;
                    }
                    for (Doc od : other.docs) {
                        Extraction oe = od.effective();
                        if (oe != null && oe.type() == DocumentType.MEDICAL_BILL && sameInvoice(e, oe)) {
                            sameInvoice.add(new ClaimFacts.ClaimRef(other.id, other.number));
                            break;
                        }
                    }
                }
                invoices.add(new ClaimFacts.InvoiceFact(d.id, e.invoiceNumber(), e.hospitalName(),
                        e.totalAmountMinor(), e.billDate(), d.verified != null, sameInvoice));
            }
        }
        List<ClaimFacts.PriorClaim> prior = priorClaims(rec);
        return new ClaimFacts(rec.id, rec.number, rec.holder.email, rec.claimedMinor, SUM_INSURED_MINOR,
                rec.claim.lossAt(), rec.claim.reportedAt(), rec.holder.policyStart.atStartOfDay(ZoneOffset.UTC).toInstant(),
                docs, invoices, prior, prior.stream().map(ClaimFacts.PriorClaim::reportedAt).toList());
    }

    private static boolean sameInvoice(Extraction a, Extraction b) {
        if (a.invoiceNumber() == null || b.invoiceNumber() == null) {
            return false;
        }
        if (!squash(a.invoiceNumber()).equals(squash(b.invoiceNumber()))) {
            return false;
        }
        return a.hospitalName() == null || b.hospitalName() == null
                || squash(a.hospitalName()).equals(squash(b.hospitalName()));
    }

    private static String squash(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private List<ClaimFacts.PriorClaim> priorClaims(ClaimRec rec) {
        List<ClaimFacts.PriorClaim> out = new ArrayList<>();
        for (ClaimRec other : claims.values()) {
            if (other != rec && other.submitted && other.holder == rec.holder && other.claim != null) {
                out.add(new ClaimFacts.PriorClaim(other.id, other.number, other.claimedMinor, other.claim.reportedAt(),
                        other.claim.status().name()));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ assignment

    private void assignOfficer(ClaimRec rec) {
        List<ReviewerAssigner.Candidate> c = new ArrayList<>();
        for (User u : users.values()) {
            if (u.role == AppRole.CLAIMS_OFFICER) {
                c.add(new ReviewerAssigner.Candidate(u.email, openItems(u.email, false)));
            }
        }
        ReviewerAssigner.leastLoaded(c).ifPresent(best -> {
            rec.assignedOfficer = best.reviewer();
            audit("system", "SYSTEM", "ASSIGNED_OFFICER", rec.number, best.reviewer());
            notifyUser(best.reviewer(), "Claim " + rec.number + " is assigned to you.", rec.number);
        });
    }

    private void assignInvestigator(ClaimRec rec) {
        List<ReviewerAssigner.Candidate> c = new ArrayList<>();
        for (User u : users.values()) {
            if (u.role == AppRole.FRAUD_INVESTIGATOR) {
                c.add(new ReviewerAssigner.Candidate(u.email, openItems(u.email, true)));
            }
        }
        ReviewerAssigner.leastLoaded(c).ifPresent(best -> {
            rec.assignedInvestigator = best.reviewer();
            audit("system", "SYSTEM", "ASSIGNED_INVESTIGATOR", rec.number, best.reviewer());
            notifyUser(best.reviewer(), "Claim " + rec.number + " needs investigation.", rec.number);
        });
        if (rec.assignedOfficer == null) {
            assignOfficer(rec);
        }
    }

    private int openItems(String email, boolean investigator) {
        int n = 0;
        for (ClaimRec r : claims.values()) {
            if (r.claim == null) {
                continue;
            }
            boolean open = r.claim.status().open() || r.claim.status() == ClaimStatus.NEEDS_INFORMATION;
            if (open && email.equals(investigator ? r.assignedInvestigator : r.assignedOfficer)) {
                n++;
            }
        }
        return n;
    }

    // ----------------------------------------------------------------------------------------- staff actions

    synchronized Map<String, Object> verifyExtraction(User u, UUID claimId, UUID docId, Map<String, Object> fields) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        requireOpen(rec);
        Doc doc = rec.docs.stream().filter(d -> d.id.equals(docId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("document"));
        if (!doc.readable) {
            throw ApiException.unprocessable("unreadable", "this file has no machine-readable text; read it by eye and"
                    + " enter the values, or ask the claimant for a clearer copy");
        }
        Extraction old = doc.effective();
        if (old == null) {
            old = new Extraction(DocumentType.OTHER, null, null, null, null, null, null, List.of());
        }
        DocumentType type = old.type();
        if (fields.get("type") instanceof String t && !t.isBlank()) {
            type = DocumentType.parse(t).orElseThrow(() -> ApiException.badRequest("invalid-type", "unknown document type"));
        }
        String hospital = text(fields, "hospitalName", old.hospitalName(), 120);
        String invoice = text(fields, "invoiceNumber", old.invoiceNumber(), 40);
        String patient = text(fields, "patientName", old.patientName(), 120);
        LocalDate date = old.billDate();
        if (fields.containsKey("billDate")) {
            String raw = String.valueOf(fields.get("billDate")).strip();
            date = raw.isEmpty() || raw.equals("null") ? null : Parsing.date(raw).orElseThrow(
                    () -> ApiException.badRequest("invalid-date", "bill date must look like 2026-10-12"));
        }
        Long amount = old.totalAmountMinor();
        if (fields.containsKey("totalAmount")) {
            String raw = String.valueOf(fields.get("totalAmount")).strip();
            amount = raw.isEmpty() || raw.equals("null") ? null : rupeesToMinor(raw);
        }
        Extraction verified = new Extraction(type, hospital, invoice, date, amount,
                old.currency() == null ? "INR" : old.currency(), patient, List.of("verified by " + u.name));
        List<String> changes = new ArrayList<>();
        int corrected = diff(changes, "hospital", old.hospitalName(), hospital)
                + diff(changes, "invoice", old.invoiceNumber(), invoice)
                + diff(changes, "date", old.billDate(), date)
                + diff(changes, "amount", old.totalAmountMinor(), amount)
                + diff(changes, "patient", old.patientName(), patient)
                + diff(changes, "type", old.type(), type);
        doc.verified = verified;
        doc.verifiedBy = u.email;
        rec.fieldsReviewed += 6;
        rec.fieldsCorrected += corrected;
        Instant now = clock.instant();
        touch(rec, now);
        audit(u.email, u.role.name(), "EXTRACTION_VERIFIED", rec.number,
                doc.fileName + (changes.isEmpty() ? ": confirmed as read" : ": " + String.join(", ", changes)));
        event(rec, "VERIFIED", null, "document verified: " + doc.fileName
                + (changes.isEmpty() ? " (no corrections)" : " (" + corrected + " correction(s))"), u.email);
        refreshAnalysis(rec, now);
        maybeEscalateToInvestigation(rec, now, "after verification");
        return staffView(u, rec);
    }

    private static int diff(List<String> out, String name, Object before, Object after) {
        if (String.valueOf(before).equals(String.valueOf(after))) {
            return 0;
        }
        out.add(name + " '" + before + "' -> '" + after + "'");
        return 1;
    }

    private static String text(Map<String, Object> f, String key, String old, int max) {
        if (!f.containsKey(key)) {
            return old;
        }
        String v = f.get(key) == null ? "" : String.valueOf(f.get(key)).strip();
        if (v.length() > max) {
            throw ApiException.badRequest("too-long", key + " is too long");
        }
        return v.isEmpty() ? null : v;
    }

    synchronized Map<String, Object> requestInfo(User u, UUID claimId, String message) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.FRAUD_INVESTIGATOR, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        String m = message == null ? "" : message.strip();
        if (m.length() < 5 || m.length() > 1000) {
            throw ApiException.badRequest("invalid-message", "say what you need from the claimant (5 to 1000 characters)");
        }
        requireOpen(rec);
        Instant now = clock.instant();
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.needsInformation();
        rec.infoRequests.add(new InfoRequest(m, u.email, now));
        rec.history.add(new Transition(before, ClaimStatus.NEEDS_INFORMATION, u.email, "information requested", now));
        touch(rec, now);
        audit(u.email, u.role.name(), "INFORMATION_REQUESTED", rec.number, m);
        event(rec, "INFO_REQUESTED", "We need something from you: " + m, "information requested: " + m, u.email);
        notifyUser(rec.holder.email, "Claim " + rec.number + ": we need more information from you.", rec.number);
        return staffView(u, rec);
    }

    synchronized Map<String, Object> addNote(User u, UUID claimId, String text) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.FRAUD_INVESTIGATOR, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        String t = text == null ? "" : text.strip();
        if (t.length() < 2 || t.length() > 2000) {
            throw ApiException.badRequest("invalid-note", "write a note (up to 2000 characters)");
        }
        rec.notes.add(new Note(clock.instant(), u.email, u.role.name(), t));
        audit(u.email, u.role.name(), "NOTE_ADDED", rec.number, t);
        return staffView(u, rec);
    }

    synchronized Map<String, Object> clearInvestigation(User u, UUID claimId, String note) {
        requireRole(u, AppRole.FRAUD_INVESTIGATOR);
        ClaimRec rec = submittedClaim(claimId);
        String n = note == null ? "" : note.strip();
        if (n.length() < 10) {
            throw ApiException.badRequest("remarks-required", "explain why the claim is cleared (at least 10 characters)");
        }
        Instant now = clock.instant();
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.investigationCleared();
        rec.actionRequired = false;
        rec.history.add(new Transition(before, ClaimStatus.ASSESSMENT, u.email, "investigation cleared: " + n, now));
        rec.notes.add(new Note(now, u.email, u.role.name(), "Cleared: " + n));
        touch(rec, now);
        audit(u.email, u.role.name(), "INVESTIGATION_CLEARED", rec.number, n);
        event(rec, "CLEARED", "Your claim is with a claims officer.", "investigation cleared: " + n, u.email);
        if (rec.assignedOfficer != null) {
            notifyUser(rec.assignedOfficer, "Claim " + rec.number + " was cleared by the investigator.", rec.number);
        } else {
            assignOfficer(rec);
        }
        return staffView(u, rec);
    }

    synchronized Map<String, Object> requireAction(User u, UUID claimId, String note) {
        requireRole(u, AppRole.FRAUD_INVESTIGATOR);
        ClaimRec rec = submittedClaim(claimId);
        if (rec.claim.status() != ClaimStatus.INVESTIGATION) {
            throw ApiException.conflict("not-investigating", "this claim is not under investigation");
        }
        String n = note == null ? "" : note.strip();
        if (n.length() < 10) {
            throw ApiException.badRequest("remarks-required", "say what action is required (at least 10 characters)");
        }
        rec.actionRequired = true;
        rec.actionNote = n;
        rec.notes.add(new Note(clock.instant(), u.email, u.role.name(), "Action required: " + n));
        touch(rec, clock.instant());
        audit(u.email, u.role.name(), "ACTION_REQUIRED", rec.number, n);
        if (rec.assignedOfficer != null) {
            notifyUser(rec.assignedOfficer, "Claim " + rec.number + ": investigator requires action.", rec.number);
        }
        return staffView(u, rec);
    }

    synchronized Map<String, Object> assess(User u, UUID claimId, String rupees) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        long minor = rupeesToMinor(rupees);
        try {
            rec.claim = rec.claim.assessed(minor, u.email);
        } catch (DomainRuleException e) {
            throw ApiException.conflict(e.code(), e.getMessage());
        }
        touch(rec, clock.instant());
        audit(u.email, u.role.name(), "ASSESSED", rec.number, "assessed " + minor + " of reserve " + rec.claim.reserveMinor());
        return staffView(u, rec);
    }

    synchronized Map<String, Object> approve(User u, UUID claimId, String remarks) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        if (rec.claim.status() != ClaimStatus.ASSESSMENT) {
            throw ApiException.conflict("not-reviewable", "only a claim in assessment can be approved; this one is "
                    + rec.claim.status() + (rec.claim.status() == ClaimStatus.INVESTIGATION
                    ? " (the investigator must clear it first)" : ""));
        }
        String r = remarks == null ? "" : remarks.strip();
        if (r.length() < 10) {
            throw ApiException.badRequest("remarks-required", "write your remarks (at least 10 characters)");
        }
        if (rec.claim.assessedMinor() == null || rec.claim.assessedMinor() == 0) {
            throw ApiException.conflict("not-assessed", "assess the payable amount before approving");
        }
        Authority auth = u.role == AppRole.ADMIN ? Authority.MANAGER : Authority.ASSESSOR;
        ApprovalChain.Request req = new ApprovalChain.Request(rec.claim.assessedMinor(),
                new ApprovalChain.Signoff(u.email, auth), rec.claim.assessedBy(), rec.signoffs,
                new ApprovalChain.Limits(cfg.assessorMaxMinor(), cfg.managerMaxMinor()));
        ApprovalDecision d = ApprovalChain.standard().decide(req);
        Instant now = clock.instant();
        touch(rec, now);
        if (d instanceof ApprovalDecision.Denied denied) {
            audit(u.email, u.role.name(), "APPROVAL_DENIED", rec.number, denied.code() + ": " + denied.why());
            throw ApiException.forbidden(denied.why());
        }
        rec.signoffs.add(new ApprovalChain.Signoff(u.email, auth));
        rec.notes.add(new Note(now, u.email, u.role.name(), "Sign-off: " + r));
        if (d instanceof ApprovalDecision.Escalated esc) {
            rec.pendingAuthority = esc.needed().name();
            audit(u.email, u.role.name(), "APPROVAL_ESCALATED", rec.number, esc.why());
            for (User a : users.values()) {
                if (a.role == AppRole.ADMIN) {
                    notifyUser(a.email, "Claim " + rec.number + " needs manager sign-off.", rec.number);
                }
            }
            return staffView(u, rec);
        }
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.approved(now);
        rec.pendingAuthority = null;
        rec.decisionRemarks = r;
        rec.decidedBy = u.email;
        rec.decidedAt = clock.instant();
        rec.history.add(new Transition(before, ClaimStatus.APPROVED, u.email, r, now));
        audit(u.email, u.role.name(), "APPROVED", rec.number, "approved " + rec.claim.approvedMinor() + ": " + r);
        event(rec, "APPROVED", "Your claim is approved for " + inr(rec.claim.approvedMinor()) + ".",
                "approved by " + u.name + ": " + r, u.email);
        notifyUser(rec.holder.email, "Claim " + rec.number + " is approved.", rec.number);
        return staffView(u, rec);
    }

    synchronized Map<String, Object> reject(User u, UUID claimId, String clause, String remarks) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        if (rec.claim.status() != ClaimStatus.ASSESSMENT) {
            throw ApiException.conflict("not-reviewable", "only a claim in assessment can be rejected; this one is "
                    + rec.claim.status() + (rec.claim.status() == ClaimStatus.INVESTIGATION
                    ? " (the investigator must clear it first)" : ""));
        }
        String[] c = clause == null ? null : CLAUSES.get(clause.strip());
        if (c == null) {
            throw ApiException.badRequest("clause-required", "a rejection must cite a policy clause: "
                    + String.join(", ", CLAUSES.keySet()));
        }
        String r = remarks == null ? "" : remarks.strip();
        if (r.length() < 10) {
            throw ApiException.badRequest("remarks-required", "write your remarks (at least 10 characters)");
        }
        Instant now = clock.instant();
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.rejected(now);
        rec.decisionClause = clause.strip();
        rec.decisionRemarks = r;
        rec.decidedBy = u.email;
        rec.decidedAt = clock.instant();
        rec.pendingAuthority = null;
        rec.history.add(new Transition(before, ClaimStatus.REJECTED, u.email, "clause " + clause + ": " + r, now));
        touch(rec, now);
        audit(u.email, u.role.name(), "REJECTED", rec.number, "clause " + clause + " " + c[0] + ": " + r);
        event(rec, "REJECTED", "A decision was made on your claim. See the letter below.",
                "rejected by " + u.name + " citing clause " + clause + ": " + r, u.email);
        notifyUser(rec.holder.email, "Claim " + rec.number + ": a decision was made.", rec.number);
        return staffView(u, rec);
    }

    synchronized Map<String, Object> settle(User u, UUID claimId) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.ADMIN);
        ClaimRec rec = submittedClaim(claimId);
        if (rec.claim.status() == ClaimStatus.SETTLED) {
            return staffView(u, rec); // idempotent: the same reference, never a second payment
        }
        if (!rec.claim.status().payable()) {
            throw ApiException.conflict("not-payable", "only an approved claim can be settled; this one is "
                    + rec.claim.status());
        }
        Instant now = clock.instant();
        ClaimStatus before = rec.claim.status();
        rec.claim = rec.claim.settled(now);
        rec.settlementRef = "PAY-" + rec.number.substring(4);
        rec.history.add(new Transition(before, ClaimStatus.SETTLED, u.email, "settled " + rec.settlementRef, now));
        audit(u.email, u.role.name(), "SETTLED", rec.number, rec.settlementRef + " for " + rec.claim.approvedMinor());
        event(rec, "SETTLED", "Payment of " + inr(rec.claim.approvedMinor()) + " has been arranged. Reference "
                + rec.settlementRef + ".", "settled " + rec.settlementRef, u.email);
        notifyUser(rec.holder.email, "Claim " + rec.number + " is settled. Reference " + rec.settlementRef + ".", rec.number);
        return staffView(u, rec);
    }

    private void touch(ClaimRec rec, Instant now) {
        if (rec.firstResponseAt == null) {
            rec.firstResponseAt = now;
        }
    }

    private void requireOpen(ClaimRec rec) {
        if (!rec.claim.status().open()) {
            throw ApiException.conflict("not-open", "this claim is " + rec.claim.status()
                    + "; it can be changed only while it is in assessment or investigation");
        }
    }

    // ----------------------------------------------------------------------------------------- admin

    synchronized Map<String, Object> rules(User u) {
        requireRole(u, AppRole.ADMIN);
        List<Object> list = new ArrayList<>();
        for (RuleConfig c : ruleSet.rules()) {
            var rule = registry.find(c.code());
            list.add(Json.of("code", c.code(), "title", rule.map(r -> r.title()).orElse(c.code()),
                    "description", rule.map(r -> r.description()).orElse(""), "weight", c.weight(),
                    "enabled", c.enabled(), "params", c.params()));
        }
        return Json.of("version", ruleSet.version(), "rules", list, "straightThrough", cfg.stpEnabled(),
                "assessorLimitMinor", cfg.assessorMaxMinor(), "managerLimitMinor", cfg.managerMaxMinor(),
                "slaHours", cfg.slaHours());
    }

    synchronized Map<String, Object> updateRule(User u, String code, Integer weight, Boolean enabled,
                                                Map<String, String> params) {
        requireRole(u, AppRole.ADMIN);
        List<RuleConfig> next = new ArrayList<>();
        boolean found = false;
        for (RuleConfig c : ruleSet.rules()) {
            if (c.code().equals(code)) {
                found = true;
                try {
                    next.add(new RuleConfig(c.code(), weight == null ? c.weight() : weight,
                            enabled == null ? c.enabled() : enabled, params == null ? c.params() : params));
                } catch (IllegalArgumentException e) {
                    throw ApiException.badRequest("invalid-rule", e.getMessage());
                }
            } else {
                next.add(c);
            }
        }
        if (!found) {
            throw ApiException.notFound("rule");
        }
        ruleSet = new RuleSet(ruleSet.version() + 1, next);
        audit(u.email, u.role.name(), "RULE_CHANGED", null, code + " -> rule set version " + ruleSet.version());
        return rules(u);
    }

    synchronized Map<String, Object> setStraightThrough(User u, boolean on) {
        requireRole(u, AppRole.ADMIN);
        cfg = new Config(cfg.slaHours(), cfg.allowPlainText(), on, cfg.assessorMaxMinor(), cfg.managerMaxMinor(), cfg.openRegistration());
        audit(u.email, u.role.name(), on ? "STRAIGHT_THROUGH_ON" : "STRAIGHT_THROUGH_OFF", null,
                on ? "low-risk small claims may be approved with no person deciding" : "a person decides every claim");
        return rules(u);
    }

    synchronized List<Object> userList(User u) {
        requireRole(u, AppRole.ADMIN);
        List<Object> out = new ArrayList<>();
        for (User x : users.values()) {
            out.add(Json.of("email", x.email, "name", x.name, "role", x.role.name(),
                    "locked", LoginThrottle.isLocked(x.lockedUntil, clock.instant()),
                    "openItems", openItems(x.email, x.role == AppRole.FRAUD_INVESTIGATOR)));
        }
        return out;
    }

    synchronized Map<String, Object> auditLog(User u, String claimNumber, int limit) {
        requireRole(u, AppRole.ADMIN);
        List<Object> out = new ArrayList<>();
        for (int i = audit.size() - 1; i >= 0 && out.size() < Math.max(1, Math.min(limit, 500)); i--) {
            AuditEvent a = audit.get(i);
            if (claimNumber != null && !claimNumber.equals(a.claimNumber())) {
                continue;
            }
            out.add(Json.of("seq", a.seq(), "at", a.at(), "actor", a.actor(), "role", a.role(), "action", a.action(),
                    "claim", a.claimNumber(), "detail", a.detail(), "hash", a.hash().substring(0, 16)));
        }
        return Json.of("events", out, "chain", verifyChain(audit));
    }

    /** Recomputes the hash chain. Any edited, removed or re-ordered event breaks it from that point on. */
    static Map<String, Object> verifyChain(List<AuditEvent> events) {
        String prev = "GENESIS";
        long expected = 1;
        for (AuditEvent a : events) {
            String h = chainHash(prev, a.seq(), a.at(), a.actor(), a.role(), a.action(), a.claimNumber(), a.detail());
            if (a.seq() != expected || !a.prevHash().equals(prev) || !a.hash().equals(h)) {
                return Json.of("valid", false, "events", events.size(), "brokenAtSeq", a.seq());
            }
            prev = a.hash();
            expected++;
        }
        return Json.of("valid", true, "events", events.size(), "brokenAtSeq", null);
    }

    synchronized List<AuditEvent> auditSnapshot() {
        return List.copyOf(audit);
    }

    private static String chainHash(String prev, long seq, Instant at, String actor, String role, String action,
                                    String claim, String detail) {
        return Sha256.hex((prev + "|" + seq + "|" + at + "|" + actor + "|" + role + "|" + action + "|" + claim + "|"
                + detail).getBytes(StandardCharsets.UTF_8));
    }

    private void audit(String actor, String role, String action, String claimNumber, String detail) {
        long seq = audit.size() + 1L;
        Instant at = clock.instant();
        String prev = audit.isEmpty() ? "GENESIS" : audit.get(audit.size() - 1).hash();
        String d = detail == null ? "" : detail;
        String h = chainHash(prev, seq, at, actor, role, action, claimNumber, d);
        audit.add(new AuditEvent(seq, at, actor, role, action, claimNumber, d, prev, h));
    }

    // --------------------------------------------------------------------------------------- notifications

    private void notifyUser(String email, String text, String claimNumber) {
        notifications.add(new Notification(UUID.randomUUID(), email, clock.instant(), text, claimNumber, new boolean[1]));
        User u = users.get(email);
        if (u != null && u.role == AppRole.POLICYHOLDER) {
            queueOutside(u, claimNumber);
        }
    }

    // ------------------------------------------------------------------------------- outside delivery (e-mail, SMS, WhatsApp)

    private static final int MAX_DELIVERY_ATTEMPTS = 3;
    private final List<Delivery.Outgoing> outbox = new ArrayList<>();
    private Delivery.Provider provider = new Delivery.Recording();

    synchronized void setProvider(Delivery.Provider p) {
        this.provider = p;
    }

    synchronized Delivery.Provider provider() {
        return provider;
    }

    /** One short pointer per chosen channel. No medical detail, amount or reason ever leaves the app. */
    private void queueOutside(User u, String claimNumber) {
        String ref = claimNumber == null ? "your policy" : "claim " + claimNumber;
        for (Delivery.Channel ch : u.channels) {
            Delivery.Outgoing o;
            switch (ch) {
                case EMAIL -> o = new Delivery.Outgoing(u.email, ch, u.email, "There is an update on " + ref,
                        "Hello " + u.name.split(" ")[0] + ",\n\nThere is an update on " + ref + ". Sign in to ClaimFlow to read it.\n\nWe never put details of your claim in an e-mail.",
                        claimNumber, clock.instant());
                default -> {
                    if (u.phone == null || !u.phoneConsent) {
                        continue;
                    }
                    o = new Delivery.Outgoing(u.email, ch, u.phone, null, "ClaimFlow: update on " + ref + ". Open the app to read it. Reply STOP to opt out.",
                            claimNumber, clock.instant());
                }
            }
            outbox.add(o);
            attempt(o);
        }
    }

    private void attempt(Delivery.Outgoing o) {
        if (o.status != Delivery.Status.QUEUED || clock.instant().isBefore(o.nextAttemptAt)) {
            return;
        }
        o.attempts++;
        try {
            provider.send(o);
            o.status = Delivery.Status.SENT;
            o.sentAt = clock.instant();
            o.lastError = null;
        } catch (Exception | LinkageError e) {
            o.lastError = e.getClass().getSimpleName();
            if (o.attempts >= MAX_DELIVERY_ATTEMPTS) {
                o.status = Delivery.Status.FAILED;
            } else {
                o.nextAttemptAt = clock.instant().plus(Duration.ofMinutes(1L << o.attempts)); // 2, 4 minutes
            }
        }
    }

    /** Called every minute by the server, and by the administrator's retry button. Returns how many messages were tried. */
    synchronized int retryOutbox() {
        int tried = 0;
        for (Delivery.Outgoing o : outbox) {
            if (o.status == Delivery.Status.QUEUED && !clock.instant().isBefore(o.nextAttemptAt)) {
                int before = o.attempts;
                attempt(o);
                if (o.attempts > before) {
                    tried++;
                }
            }
        }
        return tried;
    }

    synchronized Map<String, Object> setPreferences(User u, List<String> channels, String phone, boolean consent) {
        requireRole(u, AppRole.POLICYHOLDER);
        java.util.Set<Delivery.Channel> chosen = java.util.EnumSet.noneOf(Delivery.Channel.class);
        for (String c : channels) {
            try {
                chosen.add(Delivery.Channel.valueOf(c.strip().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("invalid-channel", "channels can be EMAIL, SMS or WHATSAPP");
            }
        }
        String ph = phone == null || phone.isBlank() ? null : phone.replace(" ", "").replace("-", "");
        if (ph != null && !Delivery.INDIA_MOBILE.matcher(ph).matches()) {
            throw ApiException.badRequest("invalid-phone", "enter an Indian mobile number like +919876543210");
        }
        boolean wantsPhone = chosen.contains(Delivery.Channel.SMS) || chosen.contains(Delivery.Channel.WHATSAPP);
        if (wantsPhone && (ph == null || !consent)) {
            throw ApiException.badRequest("consent-needed", "to use SMS or WhatsApp, give your mobile number and agree to be contacted on it");
        }
        u.channels = chosen;
        u.phone = ph;
        u.phoneConsent = ph != null && consent;
        audit(u.email, "POLICYHOLDER", "CONTACT_PREFERENCES", null, "channels " + chosen + (ph == null ? ", no phone" : ", phone given with consent"));
        return preferencesView(u);
    }

    Map<String, Object> preferencesView(User u) {
        List<Object> ch = new ArrayList<>();
        for (Delivery.Channel c : u.channels) {
            ch.add(c.name());
        }
        return Json.of("channels", ch, "phone", Delivery.maskPhone(u.phone), "phoneConsent", u.phoneConsent);
    }

    synchronized Map<String, Object> outboxView(User admin) {
        requireRole(admin, AppRole.ADMIN);
        List<Object> rows = new ArrayList<>();
        Map<String, Integer> counts = new java.util.TreeMap<>();
        for (int i = outbox.size() - 1; i >= 0; i--) {
            Delivery.Outgoing o = outbox.get(i);
            counts.merge(o.status.name(), 1, Integer::sum);
            if (rows.size() < 100) {
                rows.add(Json.of("at", o.createdAt, "to", o.channel == Delivery.Channel.EMAIL ? o.address : Delivery.maskPhone(o.address), "channel", o.channel.name(),
                        "claim", o.claimNumber, "status", o.status.name(), "attempts", o.attempts, "error", o.lastError));
            }
        }
        return Json.of("counts", counts, "items", rows, "provider", provider.getClass().getSimpleName());
    }

    synchronized List<Object> notificationsFor(User u) {
        List<Object> out = new ArrayList<>();
        for (int i = notifications.size() - 1; i >= 0 && out.size() < 100; i--) {
            Notification n = notifications.get(i);
            if (n.toEmail().equals(u.email)) { // always the caller's own: there is no id in the path to tamper with
                out.add(Json.of("id", n.id(), "at", n.at(), "text", n.text(), "claim", n.claimNumber(), "read", n.read()[0]));
            }
        }
        return out;
    }

    synchronized void markNotificationsRead(User u) {
        for (Notification n : notifications) {
            if (n.toEmail().equals(u.email)) {
                n.read()[0] = true;
            }
        }
    }

    // ------------------------------------------------------------------------------------------ reads

    synchronized List<Object> myClaims(User u) {
        requireRole(u, AppRole.POLICYHOLDER);
        List<Object> out = new ArrayList<>();
        List<ClaimRec> mine = claims.values().stream().filter(r -> r.holder == u)
                .sorted(Comparator.comparing((ClaimRec r) -> r.createdAt).reversed()).toList();
        for (ClaimRec r : mine) {
            out.add(Json.of("id", r.id, "number", r.number, "hospital", r.hospital, "claimedMinor", r.claimedMinor,
                    "status", statusLabel(r), "createdAt", r.createdAt, "submitted", r.submitted));
        }
        return out;
    }

    synchronized Map<String, Object> claimFor(User u, UUID id) {
        ClaimRec rec = claims.get(id);
        if (rec == null) {
            throw ApiException.notFound("claim");
        }
        if (u.role == AppRole.POLICYHOLDER) {
            if (rec.holder != u) {
                throw ApiException.notFound("claim"); // do not reveal that someone else's claim exists
            }
            return claimantView(rec);
        }
        if (!rec.submitted) {
            throw ApiException.notFound("claim");
        }
        return staffView(u, rec);
    }

    synchronized Map<String, Object> checklistFor(User u, UUID id) {
        return Json.of("checklist", checklist(ownClaim(u, id)));
    }

    /** The only way to read an uploaded file: an owner or staff member, with a valid token, one claim at a time. */
    synchronized Doc documentFor(User u, UUID claimId, UUID docId) {
        ClaimRec rec = claims.get(claimId);
        if (rec == null || (u.role == AppRole.POLICYHOLDER && rec.holder != u)
                || (u.role != AppRole.POLICYHOLDER && !rec.submitted)) {
            throw ApiException.notFound("document");
        }
        Doc d = rec.docs.stream().filter(x -> x.id.equals(docId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("document"));
        audit(u.email, u.role.name(), "DOCUMENT_VIEWED", rec.number, d.fileName);
        return d;
    }

    synchronized Map<String, Object> queue(User u, String scope) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.FRAUD_INVESTIGATOR, AppRole.ADMIN);
        Instant now = clock.instant();
        List<ClaimRec> list = new ArrayList<>();
        for (ClaimRec r : claims.values()) {
            if (!r.submitted || r.claim == null) {
                continue;
            }
            ClaimStatus s = r.claim.status();
            boolean open = s.open() || s == ClaimStatus.NEEDS_INFORMATION;
            boolean waitingPay = s.payable();
            boolean show;
            if (u.role == AppRole.FRAUD_INVESTIGATOR) {
                show = s == ClaimStatus.INVESTIGATION || ("all".equals(scope) && r.assignedInvestigator != null);
            } else {
                show = "all".equals(scope) || open || waitingPay || pendingManager(u, r);
            }
            if (show) {
                list.add(r);
            }
        }
        list.sort(Comparator.comparingLong((ClaimRec r) -> -priority(r, now)));
        List<Object> items = new ArrayList<>();
        for (ClaimRec r : list) {
            items.add(queueItem(r, now));
        }
        return Json.of("items", items, "scope", scope == null ? "open" : scope);
    }

    private boolean pendingManager(User u, ClaimRec r) {
        return u.role == AppRole.ADMIN && r.pendingAuthority != null;
    }

    private long priority(ClaimRec r, Instant now) {
        long age = r.submittedAt == null ? 0 : ChronoUnit.HOURS.between(r.submittedAt, now);
        long p = ReviewerAssigner.priority(r.band, r.eval == null ? 0 : r.eval.score(), age,
                r.claim.status() == ClaimStatus.NEEDS_INFORMATION);
        return r.claim.status().terminal() ? p - 20_000_000L : p;
    }

    private Map<String, Object> queueItem(ClaimRec r, Instant now) {
        Instant due = r.submittedAt.plus(Duration.ofHours(cfg.slaHours()));
        return Json.of("id", r.id, "number", r.number, "claimant", r.holder.name, "hospital", r.hospital,
                "status", r.claim.status(), "band", r.band, "score", r.eval == null ? 0 : r.eval.score(),
                "claimedMinor", r.claimedMinor, "assignedOfficer", r.assignedOfficer,
                "assignedInvestigator", r.assignedInvestigator, "submittedAt", r.submittedAt, "dueAt", due,
                "breached", breached(r, now), "waitingForClaimant", r.claim.status() == ClaimStatus.NEEDS_INFORMATION,
                "pendingManager", r.pendingAuthority != null, "actionRequired", r.actionRequired);
    }

    private boolean breached(ClaimRec r, Instant now) {
        Instant due = r.submittedAt.plus(Duration.ofHours(cfg.slaHours()));
        Instant end = r.claim.decidedAt() != null ? r.claim.decidedAt() : now;
        return end.isAfter(due);
    }

    // -------------------------------------------------------------------------------------------- views

    private String statusLabel(ClaimRec r) {
        if (!r.submitted) {
            return "Draft";
        }
        return switch (r.claim.status()) {
            case FNOL, TRIAGE -> "Received";
            case ASSESSMENT, INVESTIGATION -> "Under review";
            case NEEDS_INFORMATION -> "We need more information";
            case APPROVED, STP_APPROVED -> "Approved, payment being arranged";
            case REJECTED -> "Not payable";
            case SETTLED -> "Paid";
        };
    }

    private Map<String, Object> claimantView(ClaimRec r) {
        List<String> stages = List.of("Submitted", "Documents read", "Under review", "Decision", "Paid");
        int stage = -1;
        String next;
        if (!r.submitted) {
            next = "Add your documents and submit the claim.";
        } else {
            switch (r.claim.status()) {
                case ASSESSMENT, INVESTIGATION -> {
                    stage = 2;
                    next = "A claims officer is reviewing your documents. You do not need to do anything.";
                }
                case NEEDS_INFORMATION -> {
                    stage = 2;
                    next = "Please answer the question below so we can continue.";
                }
                case APPROVED, STP_APPROVED -> {
                    stage = 3;
                    next = "Your claim is approved. We are arranging payment.";
                }
                case REJECTED -> {
                    stage = 3;
                    next = "Your claim could not be paid. The letter below explains why and what you can do.";
                }
                case SETTLED -> {
                    stage = 4;
                    next = "Payment has been arranged.";
                }
                default -> {
                    stage = 1;
                    next = "We are reading your documents.";
                }
            }
        }
        Map<String, Object> m = Json.of("id", r.id, "number", r.number, "hospital", r.hospital,
                "treatmentDate", r.treatmentDate, "claimedMinor", r.claimedMinor, "description", r.description,
                "submitted", r.submitted, "status", statusLabel(r), "stages", stages, "stageIndex", stage,
                "nextStep", next, "targetAt", r.submittedAt == null ? null : r.submittedAt.plus(Duration.ofHours(cfg.slaHours())),
                "waiting", r.submitted && r.claim.status() == ClaimStatus.NEEDS_INFORMATION,
                "checklist", checklist(r));
        List<Object> docs = new ArrayList<>();
        for (Doc d : r.docs) {
            docs.add(docView(d, false));
        }
        m.put("documents", docs);
        List<Object> info = new ArrayList<>();
        for (InfoRequest q : r.infoRequests) {
            info.add(Json.of("message", q.message, "at", q.at, "answer", q.answer, "answeredAt", q.answeredAt,
                    "open", q.answeredAt == null));
        }
        m.put("infoRequests", info);
        List<Object> timeline = new ArrayList<>();
        for (Event e : r.events) {
            if (e.claimantText() != null) { // staff-only lines (risk, investigation) never reach the claimant
                timeline.add(Json.of("at", e.at(), "text", e.claimantText()));
            }
        }
        m.put("timeline", timeline);
        if (r.submitted && r.claim.approvedMinor() != null) {
            m.put("approvedMinor", r.claim.approvedMinor());
        }
        m.put("letter", letter(r));
        return m;
    }

    private Map<String, Object> staffView(User u, ClaimRec r) {
        Instant now = clock.instant();
        Map<String, Object> m = queueItem(r, now);
        m.put("claimant", Json.of("name", r.holder.name, "email", r.holder.email, "policy", r.holder.policyNo));
        m.put("treatmentDate", r.treatmentDate);
        m.put("description", r.description);
        m.put("reserveMinor", r.claim.reserveMinor());
        m.put("assessedMinor", r.claim.assessedMinor());
        m.put("approvedMinor", r.claim.approvedMinor());
        m.put("assessedBy", r.claim.assessedBy());
        m.put("deductibleMinor", COVERAGE.deductibleMinor());
        m.put("sumInsuredMinor", SUM_INSURED_MINOR);
        m.put("summary", r.summary);
        m.put("routing", r.routingReasons);
        m.put("ruleSetVersion", r.eval == null ? null : r.eval.ruleSetVersion());
        List<Object> signals = new ArrayList<>();
        if (r.eval != null) {
            for (FraudSignal s : r.eval.signals()) {
                signals.add(Json.of("rule", s.ruleCode(), "weight", s.weight(), "explanation", s.explanation(),
                        "evidence", s.evidence()));
            }
            m.put("skippedRules", r.eval.skipped());
        }
        m.put("signals", signals);
        List<Object> disc = new ArrayList<>();
        for (Discrepancy d : r.discrepancies) {
            disc.add(Json.of("kind", d.kind(), "severity", d.severity(), "message", d.message()));
        }
        m.put("discrepancies", disc);
        List<Object> checks = new ArrayList<>();
        for (DocChecks.Finding f : r.docFindings) {
            checks.add(Json.of("code", f.code(), "severity", f.severity(), "message", f.message()));
        }
        m.put("documentChecks", checks);
        List<Object> docs = new ArrayList<>();
        for (Doc d : r.docs) {
            docs.add(docView(d, true));
        }
        m.put("documents", docs);
        m.put("checklist", checklist(r));
        List<Object> notes = new ArrayList<>();
        for (Note n : r.notes) {
            notes.add(Json.of("at", n.at(), "author", n.author(), "role", n.role(), "text", n.text()));
        }
        m.put("notes", notes);
        List<Object> info = new ArrayList<>();
        for (InfoRequest q : r.infoRequests) {
            info.add(Json.of("message", q.message, "by", q.requestedBy, "at", q.at, "answer", q.answer,
                    "answeredAt", q.answeredAt));
        }
        m.put("infoRequests", info);
        List<Object> signoffs = new ArrayList<>();
        for (ApprovalChain.Signoff s : r.signoffs) {
            signoffs.add(Json.of("approver", s.approver(), "authority", s.authority()));
        }
        m.put("signoffs", signoffs);
        m.put("pendingAuthority", r.pendingAuthority);
        m.put("actionNote", r.actionNote);
        List<Object> history = new ArrayList<>();
        for (Transition t : r.history) {
            history.add(Json.of("at", t.at(), "from", t.from(), "to", t.to(), "actor", t.actor(), "note", t.note()));
        }
        m.put("history", history);
        List<Object> timeline = new ArrayList<>();
        for (Event e : r.events) {
            timeline.add(Json.of("at", e.at(), "kind", e.kind(), "text", e.staffText(), "actor", e.actor()));
        }
        m.put("timeline", timeline);
        List<Object> prior = new ArrayList<>();
        for (ClaimFacts.PriorClaim p : priorClaims(r)) {
            prior.add(Json.of("number", p.number(), "claimedMinor", p.claimedMinor(), "reportedAt", p.reportedAt(),
                    "status", p.status()));
        }
        m.put("priorClaims", prior);
        m.put("decisionClause", r.decisionClause);
        m.put("decisionRemarks", r.decisionRemarks);
        m.put("decidedBy", r.decidedBy);
        m.put("settlementRef", r.settlementRef);
        m.put("fieldsReviewed", r.fieldsReviewed);
        m.put("fieldsCorrected", r.fieldsCorrected);
        m.put("letter", letter(r));
        m.put("actions", actions(u, r));
        m.put("clauses", clauseList());
        return m;
    }

    private static List<Object> clauseList() {
        List<Object> out = new ArrayList<>();
        CLAUSES.forEach((k, v) -> out.add(Json.of("code", k, "title", v[0], "text", v[1])));
        return out;
    }

    private List<String> actions(User u, ClaimRec r) {
        List<String> a = new ArrayList<>();
        ClaimStatus s = r.claim.status();
        boolean officer = u.role == AppRole.CLAIMS_OFFICER || u.role == AppRole.ADMIN;
        a.add("note");
        if (s.open() && (officer || u.role == AppRole.FRAUD_INVESTIGATOR)) {
            a.add("request_info");
        }
        if (s == ClaimStatus.ASSESSMENT && officer) {
            a.addAll(List.of("verify", "assess", "approve", "reject"));
        }
        if (s == ClaimStatus.INVESTIGATION && officer) {
            a.add("verify");
        }
        if (s == ClaimStatus.INVESTIGATION && u.role == AppRole.FRAUD_INVESTIGATOR) {
            a.addAll(List.of("clear", "require_action"));
        }
        if (s.payable() && officer) {
            a.add("settle");
        }
        return a;
    }

    private Map<String, Object> docView(Doc d, boolean staff) {
        Extraction e = d.effective();
        Map<String, Object> m = Json.of("id", d.id, "fileName", d.fileName, "contentType", d.contentType,
                "size", d.bytes.length, "readable", d.readable, "at", d.at,
                "type", e == null ? null : e.type(), "typeLabel", e == null ? "Could not be read automatically" : typeLabel(e.type()),
                "verified", d.verified != null);
        if (e != null) {
            m.put("fields", Json.of("hospitalName", e.hospitalName(), "invoiceNumber", e.invoiceNumber(),
                    "billDate", e.billDate(), "totalAmountMinor", e.totalAmountMinor(), "currency", e.currency(),
                    "patientName", e.patientName()));
            m.put("warnings", e.warnings());
        }
        if (d.outcome != null) {
            m.put("source", d.outcome.source());
        }
        if (staff) {
            m.put("sha256", d.sha256);
            m.put("uploadedBy", d.uploadedBy);
            m.put("verifiedBy", d.verifiedBy);
            m.put("guardFindings", d.outcome == null ? List.of() : d.outcome.guardFindings());
            m.put("text", d.text.length() > 20_000 ? d.text.substring(0, 20_000) : d.text);
            if (d.outcome != null && d.verified != null) {
                Extraction machine = d.outcome.extraction();
                m.put("machineFields", Json.of("hospitalName", machine.hospitalName(), "invoiceNumber",
                        machine.invoiceNumber(), "billDate", machine.billDate(), "totalAmountMinor",
                        machine.totalAmountMinor(), "patientName", machine.patientName()));
            }
        }
        return m;
    }

    private static String typeLabel(DocumentType t) {
        return switch (t) {
            case MEDICAL_BILL -> "Medical bill";
            case DISCHARGE_SUMMARY -> "Discharge summary";
            case PRESCRIPTION -> "Prescription";
            case DIAGNOSTIC_REPORT -> "Diagnostic report";
            case CLAIM_FORM -> "Claim form";
            case OTHER -> "Other document";
        };
    }

    private List<Object> checklist(ClaimRec r) {
        List<Object> out = new ArrayList<>();
        for (DocumentType t : new DocumentType[] {DocumentType.MEDICAL_BILL, DocumentType.DISCHARGE_SUMMARY}) {
            Optional<Doc> found = r.docs.stream().filter(d -> d.effective() != null && d.effective().type() == t).findFirst();
            out.add(Json.of("type", t, "label", typeLabel(t), "present", found.isPresent(),
                    "fileName", found.map(d -> d.fileName).orElse(null)));
        }
        return out;
    }

    private List<String> missingLabels(ClaimRec r) {
        List<String> missing = new ArrayList<>();
        for (DocumentType t : REQUIRED.stream().sorted().toList()) {
            boolean present = r.docs.stream().anyMatch(d -> d.effective() != null && d.effective().type() == t);
            if (!present) {
                missing.add(typeLabel(t).toLowerCase(Locale.ROOT));
            }
        }
        return missing;
    }

    /** The letter the claimant receives. It cites the clause for a rejection and never mentions fraud scoring. */
    private Map<String, Object> letter(ClaimRec r) {
        if (!r.submitted) {
            return null;
        }
        ClaimStatus s = r.claim.status();
        StringBuilder b = new StringBuilder();
        if (s == ClaimStatus.REJECTED) {
            String[] c = CLAUSES.get(r.decisionClause);
            b.append("Claim ").append(r.number).append(": we are unable to pay this claim.\n\n");
            b.append("Reason: clause ").append(r.decisionClause).append(", ").append(c == null ? "" : c[0]).append(".\n");
            if (c != null) {
                b.append(c[1]).append("\n");
            }
            b.append("\nFrom the claims officer: ").append(r.decisionRemarks).append("\n\n");
            b.append("What you can do: if you have documents we have not seen, or you think we read your claim "
                    + "wrongly, reply to this claim and ask for a review. You can also raise the matter with the "
                    + "insurer's grievance officer, and if it is not resolved, with the Insurance Ombudsman.");
        } else if (s == ClaimStatus.APPROVED || s == ClaimStatus.STP_APPROVED || s == ClaimStatus.SETTLED) {
            long approved = r.claim.approvedMinor() == null ? 0 : r.claim.approvedMinor();
            b.append("Claim ").append(r.number).append(": approved for ").append(inr(approved)).append(".\n\n");
            b.append("You claimed ").append(inr(r.claimedMinor)).append(". The amount payable is limited by your sum "
                    + "insured of ").append(inr(SUM_INSURED_MINOR)).append(" and reduced by the deductible of ")
                    .append(inr(COVERAGE.deductibleMinor())).append(".\n");
            if (r.decisionRemarks != null) {
                b.append("\nFrom the claims officer: ").append(r.decisionRemarks).append("\n");
            }
            if (s == ClaimStatus.SETTLED) {
                b.append("\nPayment reference: ").append(r.settlementRef).append(".");
            }
        } else {
            return null;
        }
        return Json.of("text", b.toString(), "clause", r.decisionClause);
    }

    static String inr(long minor) {
        long rupees = minor / 100;
        String digits = Long.toString(rupees);
        StringBuilder g = new StringBuilder();
        int n = digits.length();
        for (int i = 0; i < n; i++) {
            g.append(digits.charAt(i));
            int left = n - i - 1;
            if (left > 0 && (left == 3 || (left > 3 && (left - 3) % 2 == 0))) {
                g.append(',');
            }
        }
        return "Rs. " + g + (minor % 100 == 0 ? "" : String.format(Locale.ROOT, ".%02d", minor % 100));
    }

    // ----------------------------------------------------------------------------------------- dashboard

    synchronized Map<String, Object> dashboard(User u) {
        requireRole(u, AppRole.CLAIMS_OFFICER, AppRole.FRAUD_INVESTIGATOR, AppRole.ADMIN);
        Instant now = clock.instant();
        Map<String, Object> status = new LinkedHashMap<>();
        for (ClaimStatus s : ClaimStatus.values()) {
            status.put(s.name(), 0);
        }
        Map<String, Object> risk = Json.of("LOW", 0, "MEDIUM", 0, "HIGH", 0);
        int submitted = 0;
        int completeFirst = 0;
        int flaggedThenPaid = 0;
        int breaches = 0;
        long claimedDecided = 0;
        long approvedTotal = 0;
        double hoursToDecision = 0;
        int decided = 0;
        double hoursToFirst = 0;
        int firsts = 0;
        int reviewed = 0;
        int corrected = 0;
        Map<LocalDate, Integer> perDay = new LinkedHashMap<>();
        LocalDate today = LocalDate.now(clock);
        for (int i = 13; i >= 0; i--) {
            perDay.put(today.minusDays(i), 0);
        }
        for (ClaimRec r : claims.values()) {
            if (!r.submitted || r.claim == null) {
                continue;
            }
            submitted++;
            if (r.refusedSubmits == 0) {
                completeFirst++;
            }
            status.merge(r.claim.status().name(), 1, (a, b) -> (Integer) a + 1);
            risk.merge(r.band.name(), 1, (a, b) -> (Integer) a + 1);
            LocalDate day = r.submittedAt.atZone(ZoneOffset.UTC).toLocalDate();
            perDay.computeIfPresent(day, (k, v) -> v + 1);
            if (breached(r, now)) {
                breaches++;
            }
            reviewed += r.fieldsReviewed;
            corrected += r.fieldsCorrected;
            if (r.firstResponseAt != null) {
                hoursToFirst += Duration.between(r.submittedAt, r.firstResponseAt).toMinutes() / 60.0;
                firsts++;
            }
            ClaimStatus s = r.claim.status();
            if (s == ClaimStatus.APPROVED || s == ClaimStatus.SETTLED || s == ClaimStatus.REJECTED) {
                decided++;
                claimedDecided += r.claimedMinor;
                hoursToDecision += Duration.between(r.submittedAt, r.claim.decidedAt()).toMinutes() / 60.0;
                if (s != ClaimStatus.REJECTED) {
                    approvedTotal += r.claim.approvedMinor() == null ? 0 : r.claim.approvedMinor();
                    if (r.band != RoutingPolicy.Band.LOW) {
                        flaggedThenPaid++;
                    }
                }
            }
        }
        List<Object> days = new ArrayList<>();
        perDay.forEach((k, v) -> days.add(Json.of("day", k, "count", v)));
        return Json.of("submitted", submitted, "decided", decided, "byStatus", status, "risk", risk, "perDay", days,
                "completeOnFirstSubmission", submitted == 0 ? null : (double) completeFirst / submitted,
                "flaggedThenPaid", flaggedThenPaid, "slaBreaches", breaches,
                "avgHoursToFirstResponse", firsts == 0 ? null : hoursToFirst / firsts,
                "avgHoursToDecision", decided == 0 ? null : hoursToDecision / decided,
                "fieldCorrectionRate", reviewed == 0 ? null : (double) corrected / reviewed,
                "claimedMinorDecided", claimedDecided, "approvedMinor", approvedTotal);
    }

    // ----------------------------------------------------------------------------------------- guards

    private void requireRole(User u, AppRole... allowed) {
        for (AppRole r : allowed) {
            if (u.role == r && !(r == AppRole.POLICYHOLDER && u.hospitalDesk != null)) {
                return;
            }
        }
        throw ApiException.forbidden("your role (" + u.role.name().toLowerCase(Locale.ROOT).replace('_', ' ')
                + ") cannot do this");
    }

    private ClaimRec ownClaim(User u, UUID id) {
        requireRole(u, AppRole.POLICYHOLDER);
        ClaimRec rec = claims.get(id);
        if (rec == null || rec.holder != u) {
            throw ApiException.notFound("claim");
        }
        return rec;
    }

    private ClaimRec submittedClaim(UUID id) {
        ClaimRec rec = claims.get(id);
        if (rec == null || !rec.submitted) {
            throw ApiException.notFound("claim");
        }
        return rec;
    }

    private void event(ClaimRec rec, String kind, String claimantText, String staffText, String actor) {
        rec.events.add(new Event(clock.instant(), kind, claimantText, staffText, actor));
    }
}
