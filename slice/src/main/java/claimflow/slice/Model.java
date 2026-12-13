package claimflow.slice;

import com.insurai.platform.core.ai.application.ExtractionAgent;
import com.insurai.platform.core.ai.domain.Discrepancy;
import com.insurai.platform.core.ai.domain.Extraction;
import com.insurai.platform.core.claim.domain.ApprovalChain;
import com.insurai.platform.core.claim.domain.Claim;
import com.insurai.platform.core.claim.domain.RoutingPolicy;
import com.insurai.platform.core.claim.domain.Transition;
import com.insurai.platform.core.claimfraud.domain.FraudEngine;
import com.insurai.platform.core.identity.domain.AppRole;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The in-memory records of the slice. Everything is touched only while holding the Service lock. */
final class Model {

    private Model() {
    }

    static final class User {
        final UUID id = UUID.randomUUID();
        final String email;
        final String name;
        final AppRole role;
        String hash;
        int failedAttempts;
        Instant lockedUntil;
        UUID policyId;
        String policyNo;
        LocalDate policyStart;
        String company = "Acme Corp";
        boolean hr;
        String hospitalDesk;
        java.util.Set<Delivery.Channel> channels = java.util.EnumSet.of(Delivery.Channel.EMAIL);
        String phone;
        boolean phoneConsent;

        User(String email, String name, AppRole role, String hash) {
            this.email = email;
            this.name = name;
            this.role = role;
            this.hash = hash;
        }
    }

    record Session(String email, Instant expires) {
    }

    /** A cashless request from a hospital: is the planned treatment authorised before the patient is admitted? */
    static final class PreAuth {
        final UUID id = UUID.randomUUID();
        final String number;
        final String hospital;
        final String requestedBy;
        final User member;
        final String patientName;
        final String procedure;
        final long estimateMinor;
        final LocalDate admissionDate;
        final Instant requestedAt;
        final Instant decisionDueAt;
        String status = "REQUESTED"; // REQUESTED, QUERY, APPROVED, DENIED
        String question;
        Long approvedMinor;
        String remarks;
        String clause;
        String decidedBy;
        Instant decidedAt;
        // discharge and final settlement
        Long finalBillMinor;
        Instant dischargeRequestedAt;
        Instant finalDueAt;
        String finalStatus = "NONE"; // NONE, REQUESTED, SETTLED
        Long payableMinor;
        String finalBy;
        Instant finalAt;
        boolean decisionBreachLogged;
        boolean finalBreachLogged;
        final List<String> facts = new ArrayList<>();
        final List<String> timeline = new ArrayList<>();

        PreAuth(String number, String hospital, String requestedBy, User member, String patientName, String procedure, long estimateMinor,
                LocalDate admissionDate, Instant requestedAt, Instant decisionDueAt) {
            this.number = number;
            this.hospital = hospital;
            this.requestedBy = requestedBy;
            this.member = member;
            this.patientName = patientName;
            this.procedure = procedure;
            this.estimateMinor = estimateMinor;
            this.admissionDate = admissionDate;
            this.requestedAt = requestedAt;
            this.decisionDueAt = decisionDueAt;
        }
    }

    /** A place on the member list. The code itself is never stored, only a hash of it. */
    static final class Invite {
        final String email;
        final String name;
        final String company;
        final String codeHash;
        final Instant createdAt;
        final Instant expires;
        final String invitedBy;
        int attempts;
        boolean used;

        Invite(String email, String name, String company, String codeHash, Instant createdAt, Instant expires, String invitedBy) {
            this.email = email;
            this.name = name;
            this.company = company;
            this.codeHash = codeHash;
            this.createdAt = createdAt;
            this.expires = expires;
            this.invitedBy = invitedBy;
        }
    }

    static final class Doc {
        final UUID id = UUID.randomUUID();
        final String fileName;
        final String contentType;
        final String sha256;
        final byte[] bytes;
        final String text;
        final boolean readable;
        final ExtractionAgent.Outcome outcome;
        final Instant at;
        final String uploadedBy;
        Extraction verified;
        String verifiedBy;

        Doc(String fileName, String contentType, String sha256, byte[] bytes, String text, boolean readable,
            ExtractionAgent.Outcome outcome, Instant at, String uploadedBy) {
            this.fileName = fileName;
            this.contentType = contentType;
            this.sha256 = sha256;
            this.bytes = bytes;
            this.text = text;
            this.readable = readable;
            this.outcome = outcome;
            this.at = at;
            this.uploadedBy = uploadedBy;
        }

        Long imgHash;
        java.util.Set<String> shingles;
        boolean fingerprinted;

        void ensureFingerprint() {
            if (!fingerprinted) {
                fingerprinted = true;
                imgHash = contentType != null && contentType.startsWith("image/") ? DocChecks.imageHash(bytes) : null;
                shingles = DocChecks.shingles(text);
            }
        }

        /** What the rest of the system uses: the officer's verified values, else the machine's reading. */
        Extraction effective() {
            if (verified != null) {
                return verified;
            }
            return readable && outcome != null ? outcome.extraction() : null;
        }
    }

    record Note(Instant at, String author, String role, String text) {
    }

    static final class InfoRequest {
        final UUID id = UUID.randomUUID();
        final String message;
        final String requestedBy;
        final Instant at;
        String answer;
        Instant answeredAt;

        InfoRequest(String message, String requestedBy, Instant at) {
            this.message = message;
            this.requestedBy = requestedBy;
            this.at = at;
        }
    }

    /** One line of a claim's history, written once for the claimant and once for staff. */
    record Event(Instant at, String kind, String claimantText, String staffText, String actor) {
    }

    static final class ClaimRec {
        final UUID id = UUID.randomUUID();
        final String number;
        final User holder;
        final String hospital;
        final String description;
        final LocalDate treatmentDate;
        long claimedMinor;
        final Instant createdAt;
        final List<Doc> docs = new ArrayList<>();
        final List<Note> notes = new ArrayList<>();
        final List<InfoRequest> infoRequests = new ArrayList<>();
        final List<Transition> history = new ArrayList<>();
        final List<Event> events = new ArrayList<>();
        final List<ApprovalChain.Signoff> signoffs = new ArrayList<>();
        Claim claim;
        boolean submitted;
        Instant submittedAt;
        Instant firstResponseAt;
        FraudEngine.Evaluation eval;
        RoutingPolicy.Band band = RoutingPolicy.Band.LOW;
        List<Discrepancy> discrepancies = List.of();
        List<DocChecks.Finding> docFindings = List.of();
        List<String> routingReasons = List.of();
        String summary = "";
        String assignedOfficer;
        String assignedInvestigator;
        boolean actionRequired;
        String actionNote;
        String decisionClause;
        String decisionRemarks;
        String decidedBy;
        Instant decidedAt;
        String pendingAuthority;
        String settlementRef;
        int fieldsReviewed;
        int fieldsCorrected;
        int refusedSubmits;

        ClaimRec(String number, User holder, String hospital, String description, LocalDate treatmentDate,
                 long claimedMinor, Instant createdAt) {
            this.number = number;
            this.holder = holder;
            this.hospital = hospital;
            this.description = description;
            this.treatmentDate = treatmentDate;
            this.claimedMinor = claimedMinor;
            this.createdAt = createdAt;
        }
    }

    record AuditEvent(long seq, Instant at, String actor, String role, String action, String claimNumber,
                      String detail, String prevHash, String hash) {
    }

    record Notification(UUID id, String toEmail, Instant at, String text, String claimNumber, boolean[] read) {
    }
}
