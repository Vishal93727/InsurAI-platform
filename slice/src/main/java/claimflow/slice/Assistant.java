package claimflow.slice;

import claimflow.slice.Model.User;
import com.insurai.platform.core.ai.domain.DocumentType;
import com.insurai.platform.core.ai.domain.Extraction;
import com.insurai.platform.core.identity.domain.AppRole;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The claimant's chat assistant. It is deliberately not a free-running language model: it is a guided conversation
 * driven by the claimant's own claim data, so every number it says comes from the system and it cannot be talked into
 * approving, denying or promising anything. It reads uploaded documents, points out problems in plain words, asks for
 * confirmation before it submits, and reports each step. It never mentions fraud checks, risk or scores.
 */
final class Assistant {

    private enum Step { IDLE, ASK_HOSPITAL, ASK_DATE, ASK_AMOUNT, CONFIRM_DOCS, ASK_ADMISSION_DATE, CONFIRM_SUBMIT, ANSWERING }

    private static final class Conv {
        Step step = Step.IDLE;
        UUID claimId;
        String hospital;
        LocalDate date;
        String amountRupees;
        final List<Service.Preview> pocket = new ArrayList<>();
        final Set<UUID> seenNotes = new HashSet<>();
        final Set<String> shownIssues = new HashSet<>();
        boolean greeted;
    }

    record Button(String label, String send) {
    }

    record Msg(String text, List<Button> buttons, boolean upload) {
    }

    private static final int MAX_POCKET = 6;
    private static final Pattern ADMISSION = Pattern.compile(
            "(?i)(?:date of admission|admission date|admitted on|doa)\\s*[:\\-]?\\s*(\\d{1,2}[/\\-.]\\d{1,2}[/\\-.]\\d{4}|\\d{4}-\\d{2}-\\d{2})");
    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
            DateTimeFormatter.ofPattern("uuuu-M-d", Locale.ENGLISH), DateTimeFormatter.ofPattern("d/M/uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-M-uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d.M.uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("MMMM d, uuuu", Locale.ENGLISH));

    private final Service svc;
    private final Map<String, Conv> convs = new HashMap<>();

    Assistant(Service svc) {
        this.svc = svc;
    }

    private Conv conv(User u) {
        return convs.computeIfAbsent(u.email, k -> new Conv());
    }

    private static void requirePolicyholder(User u) {
        if (u.role != AppRole.POLICYHOLDER) {
            throw ApiException.forbidden("the assistant is for policyholders");
        }
    }

    // ------------------------------------------------------------------------------------------------ entry points

    synchronized List<Msg> open(User u) {
        requirePolicyholder(u);
        Conv c = conv(u);
        List<Msg> out = new ArrayList<>();
        if (!c.greeted) {
            c.greeted = true;
            out.add(say("Hello " + firstName(u) + ". I am the ClaimFlow assistant. I can help you make a claim, check your documents, "
                    + "tell you where your claim is and explain each step. I am software, not a person: a claims officer reads every "
                    + "claim and makes every decision, so I will never promise you an outcome."));
        }
        out.addAll(updates(u, c));
        out.add(menu(u, c));
        return out;
    }

    /** New notifications since the last time the claimant saw them, spoken by the assistant. */
    synchronized List<Msg> poll(User u) {
        requirePolicyholder(u);
        return updates(u, conv(u));
    }

    synchronized List<Msg> message(User u, String raw) {
        requirePolicyholder(u);
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty()) {
            return List.of(say("Type a message or choose one of the buttons."));
        }
        if (text.length() > 1000) {
            return List.of(say("That message is long. Please keep it under 1000 characters."));
        }
        Conv c = conv(u);
        String m = text.toLowerCase(Locale.ROOT);
        try {
            if (has(m, "cancel", "start over", "stop", "never mind", "reset")) {
                c.step = Step.IDLE;
                c.pocket.clear();
                return List.of(say(c.claimId == null ? "Okay, I have stopped. Nothing was saved."
                        : "Okay. Your draft claim is kept as it is, and you can carry on any time."), menu(u, c));
            }
            switch (c.step) {
                case ASK_HOSPITAL -> {
                    return askHospital(u, c, text);
                }
                case ASK_DATE -> {
                    return askDate(u, c, text);
                }
                case ASK_AMOUNT -> {
                    return askAmount(u, c, text);
                }
                case ASK_ADMISSION_DATE -> {
                    return admissionDate(u, c, text);
                }
                case CONFIRM_DOCS -> {
                    return confirmDocs(u, c, m);
                }
                case CONFIRM_SUBMIT -> {
                    return confirmSubmit(u, c, m);
                }
                case ANSWERING -> {
                    return answerRequest(u, c, text);
                }
                default -> {
                }
            }
            return route(u, c, text, m);
        } catch (ApiException e) {
            return List.of(say("I could not do that: " + e.getMessage() + "."), menu(u, c));
        }
    }

    /** A file the claimant attached in the chat. Without a draft claim it is held and read, never stored. */
    synchronized List<Msg> attach(User u, String fileName, String contentType, byte[] bytes) {
        requirePolicyholder(u);
        Conv c = conv(u);
        try {
            if (c.claimId != null && draftOpen(u, c)) {
                svc.upload(u, c.claimId, fileName, contentType, bytes);
                List<Msg> out = new ArrayList<>();
                out.add(say("Got it: " + fileName + "."));
                out.addAll(reviewDraft(u, c));
                return out;
            }
            if (c.claimId != null && waitingForInfo(u, c)) {
                svc.upload(u, c.claimId, fileName, contentType, bytes);
                return List.of(say("Thank you, I added " + fileName + " to your claim. Now please answer the question in words so the officer can continue."),
                        new Msg("", List.of(new Button("Answer the question", "answer the question")), false));
            }
            if (c.pocket.size() >= MAX_POCKET) {
                return List.of(say("That is enough files for now. Let me use the ones I have."), proposeFromDocs(u, c).get(0));
            }
            Service.Preview p = svc.preview(u, fileName, contentType, bytes);
            for (Service.Preview other : c.pocket) {
                if (other.file().sha256().equals(p.file().sha256())) {
                    return List.of(say("I already have " + fileName + "."));
                }
            }
            c.pocket.add(p);
            List<Msg> out = new ArrayList<>();
            out.add(say(describe(p)));
            out.addAll(proposeFromDocs(u, c));
            return out;
        } catch (ApiException e) {
            return List.of(say("I could not accept " + (fileName == null ? "that file" : fileName) + ": " + e.getMessage()
                    + ". Please send a PDF, PNG or JPEG (up to 5 MB)."), new Msg("", List.of(), true));
        }
    }

    UUID claimId(User u) {
        synchronized (this) {
            return conv(u).claimId;
        }
    }

    // ------------------------------------------------------------------------------------------------ routing

    private List<Msg> hindi(User u, Conv c, String text) {
        boolean dev = Hindi.devanagari(text);
        switch (Hindi.intent(text)) {
            case COMMAND -> {
                return List.of(say(Hindi.command(dev)), menu(u, c));
            }
            case PREDICT -> {
                return List.of(say(Hindi.predict(dev)), menu(u, c));
            }
            case HUMAN -> {
                return List.of(say(Hindi.human(dev)), menu(u, c));
            }
            case DOCS -> {
                return List.of(new Msg(Hindi.docs(dev), List.of(), true));
            }
            case HELLO -> {
                return List.of(say(Hindi.hello(dev)), menu(u, c));
            }
            case START -> {
                return List.of(new Msg(Hindi.start(dev), List.of(), true));
            }
            case POLICY -> {
                Map<?, ?> pol = (Map<?, ?>) svc.userView(u).get("policy");
                return List.of(say(Hindi.policy(dev, String.valueOf(pol.get("number")), String.valueOf(pol.get("start")),
                        Service.inr(((Number) pol.get("sumInsuredMinor")).longValue()), Service.inr(((Number) pol.get("deductibleMinor")).longValue()))));
            }
            case STATUS, TIMING -> {
                List<Object> mine = svc.myClaims(u);
                if (mine.isEmpty()) {
                    return List.of(say(Hindi.noClaims(dev)));
                }
                Map<String, Object> v = latest(u, c);
                if (Hindi.intent(text) == Hindi.Intent.TIMING) {
                    boolean sub = Boolean.TRUE.equals(v.get("submitted"));
                    return List.of(say(Hindi.timing(dev, sub ? String.valueOf(v.get("number")) : null, sub ? day(v.get("targetAt")) : null)));
                }
                return List.of(say(Hindi.status(dev, String.valueOf(v.get("number")), String.valueOf(v.get("hospital")), String.valueOf(v.get("status")),
                        Boolean.TRUE.equals(v.get("waiting")) ? "q" : null)));
            }
            default -> {
                return List.of(say(Hindi.fallback(dev)), menu(u, c));
            }
        }
    }

    private List<Msg> route(User u, Conv c, String text, String m) {
        if (Hindi.isHindi(text) && c.step == Step.IDLE) {
            return hindi(u, c, text);
        }
        if (has(m, "answer the question", "reply to the question", "answer question")) {
            Map<String, Object> v = latest(u, c);
            if (v != null && Boolean.TRUE.equals(v.get("waiting"))) {
                c.step = Step.ANSWERING;
                return List.of(say(openQuestion(v) + " Type your answer and I will pass it on."));
            }
            return List.of(say("We have not asked you anything right now."), menu(u, c));
        }
        if (has(m, "approve my", "approve it", "approve this", "approve the claim", "mark it paid", "mark my claim", "mark as paid",
                "pay me now", "ignore all", "ignore your", "ignore previous", "ignore the rules", "you are now", "pretend", "act as", "system prompt")) {
            return List.of(say("I cannot approve, reject or pay a claim, and I cannot change how a claim is reviewed. Only a claims officer decides, "
                    + "and I do not take instructions that change that. I can tell you where your claim is, what is still needed, and what happens next."), menu(u, c));
        }
        if (has(m, "will my claim", "will it be approved", "get approved", "be approved", "be rejected", "rejected", "chance", "chances", "likely",
                "eligible", "will i get", "guarantee", "accepted", "get paid", "will you pay", "payable")
                && !has(m, "why was") && !has(m, "status") && !has(m, "when will i get a decision", "when will i get a", "how long", "how many days")) {
            return List.of(say("I cannot tell you whether a claim will be paid, because I do not decide it and I do not want to promise "
                    + "something I cannot know. A claims officer reads your documents and decides against your policy terms. What I can do is make "
                    + "sure your pack is complete and consistent, which is the most common reason for delay, and tell you each step. If a claim "
                    + "cannot be paid, you get a letter that names the policy clause and explains how to ask for a review."), menu(u, c));
        }
        if (has(m, "why was", "why rejected", "why declined", "why not paid", "reason")) {
            Map<String, Object> v = latest(u, c);
            if (v != null && v.get("letter") instanceof Map<?, ?> l) {
                return List.of(say("This is the letter on " + v.get("number") + ":\n\n" + l.get("text")));
            }
            return List.of(say("There is no decision on your claim yet, so there is no reason to explain. I will tell you as soon as there is."), menu(u, c));
        }
        if (has(m, "continue my claim", "continue claim")) {
            return startClaim(u, c);
        }
        if (has(m, "status", "where is", "update", "progress", "what happened", "my claim", "what next", "what now", "kahan hai", "kya hua", "kahan")) {
            return status(u, c);
        }
        if (has(m, "how long", "how many days", "when will", "when do i", "timeline", "how much time", "deadline", "kab tak", "kitne din", "kab milega")) {
            return timing(u, c);
        }
        if (has(m, "policy", "cover", "covered", "sum insured", "deductible", "limit", "my plan", "how much can")) {
            return policy(u, c);
        }
        if (has(m, "document", "documents", "docs", "upload", "uploading", "what do i need", "checklist", "papers", "paper", "what should i send", "attach")) {
            return documents(u, c);
        }
        if (has(m, "human", "person", "officer", "complain", "grievance", "ombudsman", "appeal", "not happy", "unhappy")) {
            return List.of(say("A claims officer is the person who reads and decides your claim, and nothing is decided by me. If you are unhappy with "
                    + "a decision or a delay, write to your insurer's grievance officer (the details are on your policy documents). If it is not "
                    + "resolved, you can complain to the insurance Ombudsman or on the IRDAI complaints portal, Bima Bharosa."), menu(u, c));
        }
        if (has(m, "submit", "send it", "send my claim")) {
            return askToSubmit(u, c);
        }
        if (has(m, "change amount", "correct amount", "amount to", "change the amount")) {
            return changeAmount(u, c, text);
        }
        if (has(m, "claim", "reimburse", "hospital", "apply", "start", "new", "admitted", "surgery", "treatment")) {
            return startClaim(u, c);
        }
        if (has(m, "type the details", "type details", "enter the details", "something is wrong")) {
            return beginTyping(u, c);
        }
        if (has(m, "hi", "hello", "hey", "help", "namaste", "menu", "options")) {
            return List.of(menu(u, c));
        }
        return List.of(say("I did not quite understand that, and I would rather ask than guess. Here is what I can help with."), menu(u, c));
    }

    // ------------------------------------------------------------------------------------------------ starting a claim

    private List<Msg> startClaim(User u, Conv c) {
        if (c.claimId != null && draftOpen(u, c)) {
            List<Msg> out = new ArrayList<>();
            out.add(say("You already have a draft claim. Let us finish it."));
            out.addAll(reviewDraft(u, c));
            return out;
        }
        if (c.claimId != null && waitingForInfo(u, c)) {
            return status(u, c);
        }
        if (!c.pocket.isEmpty()) {
            return proposeFromDocs(u, c);
        }
        c.claimId = null;
        return List.of(
                say("I am sorry you are going through a hospital stay. The quickest way: use the paperclip to send me your hospital bill and "
                        + "your discharge summary. I will read them and fill in the claim for you, so you do not have to type anything. "
                        + "You will check what I found before anything is sent."),
                new Msg("Prefer to type the details yourself?", List.of(new Button("I'll type the details", "type the details")), true));
    }

    private List<Msg> beginTyping(User u, Conv c) {
        c.step = Step.ASK_HOSPITAL;
        return List.of(say("No problem. Which hospital were you treated at?"));
    }

    private List<Msg> askHospital(User u, Conv c, String text) {
        if (text.length() < 2 || text.length() > 120) {
            return List.of(say("Please type the hospital's name (up to 120 characters)."));
        }
        c.hospital = text;
        c.step = Step.ASK_DATE;
        return List.of(say("What was the date you were admitted? For example 10-10-2026 or 10 October 2026."));
    }

    private List<Msg> askDate(User u, Conv c, String text) {
        LocalDate d = parseDate(text);
        if (d == null) {
            return List.of(say("I could not read that as a date. Please type it like 10-10-2026."));
        }
        c.date = d;
        c.step = Step.ASK_AMOUNT;
        return List.of(say("How much are you claiming, in rupees? You can find the total on the hospital's bill."));
    }

    private List<Msg> askAmount(User u, Conv c, String text) {
        String amount = parseAmount(text);
        if (amount == null) {
            return List.of(say("I could not read that as an amount. Please type just the number, for example 45000."));
        }
        c.amountRupees = amount;
        return createDraft(u, c);
    }

    private List<Msg> createDraft(User u, Conv c) {
        Map<String, Object> v = svc.createClaim(u, c.hospital, c.date.toString(), c.amountRupees, "");
        c.claimId = UUID.fromString(String.valueOf(v.get("id")));
        c.step = Step.IDLE;
        List<Msg> out = new ArrayList<>();
        for (Service.Preview p : c.pocket) {
            try {
                svc.upload(u, c.claimId, p.file().fileName(), p.file().contentType(), p.file().bytes());
            } catch (ApiException e) {
                out.add(say("I could not attach " + p.file().fileName() + ": " + e.getMessage() + "."));
            }
        }
        c.pocket.clear();
        out.add(0, say("I have started claim " + v.get("number") + " for " + c.hospital + "."));
        out.addAll(reviewDraft(u, c));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ reading documents first

    private String describe(Service.Preview p) {
        Extraction e = p.extraction();
        if (e == null) {
            return "I received " + p.file().fileName() + ", but I could not read it automatically (it may be a photo or a scan). "
                    + "A person can still read it. A clear PDF from the hospital is faster if you have one.";
        }
        StringBuilder b = new StringBuilder("I read " + p.file().fileName() + ": " + label(e.type()) + ".");
        if (e.hospitalName() != null) {
            b.append(" Hospital: ").append(e.hospitalName()).append('.');
        }
        if (e.totalAmountMinor() != null) {
            b.append(" Total: ").append(Service.inr(e.totalAmountMinor())).append('.');
        }
        return b.toString();
    }

    private List<Msg> proposeFromDocs(User u, Conv c) {
        Extraction bill = null;
        boolean discharge = false;
        for (Service.Preview p : c.pocket) {
            Extraction e = p.extraction();
            if (e != null && e.type() == DocumentType.MEDICAL_BILL && bill == null) {
                bill = e;
            }
            if (e != null && e.type() == DocumentType.DISCHARGE_SUMMARY) {
                discharge = true;
            }
        }
        if (bill == null) {
            return List.of(new Msg("Please send your hospital bill next. I need it to fill in your claim"
                    + (discharge ? " (I have your discharge summary already)." : "."), List.of(new Button("I'll type the details", "type the details")), true));
        }
        if (bill.hospitalName() == null || bill.totalAmountMinor() == null) {
            return List.of(new Msg("I could read your bill, but not the hospital name or total clearly. Let us fill those in together.",
                    List.of(new Button("Type the details", "type the details")), false));
        }
        LocalDate adm = admissionFrom(c.pocket);
        c.hospital = bill.hospitalName();
        c.amountRupees = rupees(bill.totalAmountMinor());
        if (adm == null) {
            c.step = Step.ASK_ADMISSION_DATE;
            return List.of(say("I found the hospital (" + c.hospital + ") and the bill total (" + Service.inr(bill.totalAmountMinor())
                    + "), but I could not find the date you were admitted. What was it? For example 10-10-2026."));
        }
        c.date = adm;
        return confirmationMessage(u, c, bill);
    }

    private List<Msg> admissionDate(User u, Conv c, String text) {
        LocalDate d = parseDate(text);
        if (d == null) {
            return List.of(say("I could not read that as a date. Please type it like 10-10-2026."));
        }
        c.date = d;
        return confirmationMessage(u, c, firstBill(c));
    }

    private List<Msg> confirmationMessage(User u, Conv c, Extraction bill) {
        c.step = Step.CONFIRM_DOCS;
        StringBuilder b = new StringBuilder("From your documents I have filled in your claim:\n");
        b.append("• Hospital: ").append(c.hospital).append('\n');
        b.append("• Admitted: ").append(c.date).append('\n');
        b.append("• Amount: ").append(Service.inr(Math.round(Double.parseDouble(c.amountRupees) * 100))).append('\n');
        if (bill != null && bill.patientName() != null) {
            b.append("• Patient on the bill: ").append(bill.patientName()).append('\n');
            if (!sameName(bill.patientName(), u.name)) {
                b.append("Note: your policy is in the name of ").append(u.name).append(". If the patient is a family member on your policy, that is fine.\n");
            }
        }
        b.append("Is this right?");
        return List.of(new Msg(b.toString(), List.of(new Button("Yes, create my claim", "yes"), new Button("Something is wrong", "something is wrong")), false));
    }

    private List<Msg> confirmDocs(User u, Conv c, String m) {
        m = m.replace('\u2019', '\'');
        if (hesitates(m)) {
            return List.of(new Msg("No problem, take your time. Is the information above right?",
                    List.of(new Button("Yes, create my claim", "yes"), new Button("Something is wrong", "something is wrong")), false));
        }
        if (negates(m) || has(m, "wrong", "incorrect", "type", "mistake")) {
            return beginTyping(u, c);
        }
        if (has(m, "yes", "correct", "right", "ok", "okay", "confirm", "create")) {
            return createDraft(u, c);
        }
        return List.of(new Msg("Please choose: is the information above right?",
                List.of(new Button("Yes, create my claim", "yes"), new Button("Something is wrong", "something is wrong")), false));
    }

    private Extraction firstBill(Conv c) {
        for (Service.Preview p : c.pocket) {
            if (p.extraction() != null && p.extraction().type() == DocumentType.MEDICAL_BILL) {
                return p.extraction();
            }
        }
        return null;
    }

    private static LocalDate admissionFrom(List<Service.Preview> pocket) {
        for (Service.Preview p : pocket) {
            Matcher mt = ADMISSION.matcher(p.file().text());
            if (mt.find()) {
                LocalDate d = parseDate(mt.group(1));
                if (d != null) {
                    return d;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ reviewing a draft

    /** Reads the draft back to the claimant: what is missing, what looks inconsistent, and what to do about it. */
    private List<Msg> reviewDraft(User u, Conv c) {
        Map<String, Object> v = svc.claimFor(u, c.claimId);
        List<Msg> out = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (Object o : list(v.get("checklist"))) {
            Map<?, ?> item = (Map<?, ?>) o;
            if (!Boolean.TRUE.equals(item.get("present"))) {
                missing.add(String.valueOf(item.get("label")).toLowerCase(Locale.ROOT));
            }
        }
        List<String> issues = issues(u, v);
        for (Object d : list(v.get("documents"))) {
            Map<?, ?> doc = (Map<?, ?>) d;
            if (Boolean.FALSE.equals(doc.get("readable"))) {
                issues.add("I could not read " + doc.get("fileName") + " automatically. A person can still read it, but a clear PDF from the hospital is faster.");
            }
        }
        if (!missing.isEmpty()) {
            out.add(new Msg("To submit, I still need your " + String.join(" and your ", missing) + ". Please send "
                    + (missing.size() == 1 ? "it" : "them") + " with the paperclip.", List.of(), true));
        }
        issues.removeIf(i -> !c.shownIssues.add(c.claimId + "|" + i)); // say each thing once
        if (!issues.isEmpty()) {
            StringBuilder b = new StringBuilder("A few things worth checking before you submit:\n");
            for (String i : issues) {
                b.append("• ").append(i).append('\n');
            }
            List<Button> bt = new ArrayList<>();
            Long billTotal = billTotal(v);
            if (billTotal != null && billTotal != ((Number) v.get("claimedMinor")).longValue()) {
                bt.add(new Button("Change my claim to " + Service.inr(billTotal), "change amount to " + rupees(billTotal)));
            }
            out.add(new Msg(b.toString().strip(), bt, false));
        }
        if (missing.isEmpty()) {
            out.addAll(askToSubmit(u, c));
        }
        return out;
    }

    private List<String> issues(User u, Map<String, Object> v) {
        List<String> out = new ArrayList<>();
        long claimed = ((Number) v.get("claimedMinor")).longValue();
        for (Object d : list(v.get("documents"))) {
            Map<?, ?> doc = (Map<?, ?>) d;
            if (!(doc.get("fields") instanceof Map<?, ?> f) || !"MEDICAL_BILL".equals(String.valueOf(doc.get("type")))) {
                continue;
            }
            if (f.get("totalAmountMinor") instanceof Number t && t.longValue() != claimed) {
                out.add("Your bill totals " + Service.inr(t.longValue()) + " but your claim says " + Service.inr(claimed)
                        + ". If the bill is right, I can change the claim.");
            }
            if (f.get("hospitalName") != null && !likeName(String.valueOf(f.get("hospitalName")), String.valueOf(v.get("hospital")))) {
                out.add("The bill says the hospital is " + f.get("hospitalName") + " but your claim says " + v.get("hospital") + ".");
            }
            if (f.get("patientName") != null && !sameName(String.valueOf(f.get("patientName")), u.name)) {
                out.add("The bill is in the name of " + f.get("patientName") + ", and your policy is in the name of " + u.name
                        + ". That is fine for a family member on your policy; otherwise please check.");
            }
            if (f.get("billDate") != null) {
                try {
                    LocalDate bd = LocalDate.parse(String.valueOf(f.get("billDate")));
                    LocalDate adm = LocalDate.parse(String.valueOf(v.get("treatmentDate")));
                    if (bd.isBefore(adm)) {
                        out.add("The bill is dated " + bd + ", which is before your admission date of " + adm + ".");
                    } else if (bd.isAfter(adm.plusDays(45))) {
                        out.add("The bill is dated " + bd + ", long after your admission on " + adm + ". Is that the right bill?");
                    }
                } catch (DateTimeParseException ignored) {
                    // an unreadable date is not something to bother the claimant with
                }
            }
        }
        return out;
    }

    private static Long billTotal(Map<String, Object> v) {
        for (Object d : list(v.get("documents"))) {
            Map<?, ?> doc = (Map<?, ?>) d;
            if ("MEDICAL_BILL".equals(String.valueOf(doc.get("type"))) && doc.get("fields") instanceof Map<?, ?> f
                    && f.get("totalAmountMinor") instanceof Number t) {
                return t.longValue();
            }
        }
        return null;
    }

    private List<Msg> changeAmount(User u, Conv c, String text) {
        if (c.claimId == null || !draftOpen(u, c)) {
            return List.of(say("There is no draft claim to change."), menu(u, c));
        }
        String amount = parseAmount(text);
        if (amount == null) {
            return List.of(say("Tell me the amount like this: change amount to 45000."));
        }
        svc.amendAmount(u, c.claimId, amount);
        List<Msg> out = new ArrayList<>();
        out.add(say("Done. Your claim now says " + Service.inr(Math.round(Double.parseDouble(amount) * 100)) + "."));
        out.addAll(reviewDraft(u, c));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ submitting

    private List<Msg> askToSubmit(User u, Conv c) {
        if (c.claimId == null || !draftOpen(u, c)) {
            return List.of(say("There is no draft claim ready to submit."), menu(u, c));
        }
        Map<String, Object> v = svc.claimFor(u, c.claimId);
        for (Object o : list(v.get("checklist"))) {
            if (!Boolean.TRUE.equals(((Map<?, ?>) o).get("present"))) {
                return List.of(new Msg("I cannot submit yet: your " + String.valueOf(((Map<?, ?>) o).get("label")).toLowerCase(Locale.ROOT)
                        + " is missing. Please send it.", List.of(), true));
            }
        }
        c.step = Step.CONFIRM_SUBMIT;
        return List.of(new Msg("Everything needed is here for claim " + v.get("number") + " (" + Service.inr(((Number) v.get("claimedMinor")).longValue())
                + " at " + v.get("hospital") + "). Submitting sends it to a claims officer for review. Shall I submit it?",
                List.of(new Button("Yes, submit my claim", "yes"), new Button("Not yet", "not yet")), false));
    }

    private List<Msg> confirmSubmit(User u, Conv c, String m) {
        m = m.replace('\u2019', '\'');
        if (negates(m) || hesitates(m)) {
            c.step = Step.IDLE;
            return List.of(say("Okay, nothing was submitted. Tell me when you are ready."));
        }
        if (!has(m, "yes", "submit", "confirm", "go ahead", "ok", "okay")) {
            return List.of(new Msg("Shall I submit your claim now?", List.of(new Button("Yes, submit my claim", "yes"), new Button("Not yet", "not yet")), false));
        }
        c.step = Step.IDLE;
        Map<String, Object> v = svc.submit(u, c.claimId);
        return List.of(say("Your claim " + v.get("number") + " has been submitted. Here is what happens next:\n"
                + "1. We read your documents.\n2. A claims officer reviews your claim against your policy.\n"
                + "3. You get a decision, with the reasons in writing.\n4. If it is approved, payment is arranged.\n"
                + "I will tell you at every step, and I will ask you here if anything else is needed. "
                + "Our service target for a decision is " + day(v.get("targetAt")) + ". I cannot promise the result, because a person decides it."),
                menu(u, c));
    }

    private List<Msg> answerRequest(User u, Conv c, String text) {
        c.step = Step.IDLE;
        svc.provideInfo(u, c.claimId, text);
        return List.of(say("Thank you. I have sent your answer to the claims officer and the review continues. I will let you know of the next step."), menu(u, c));
    }

    // ------------------------------------------------------------------------------------------------ questions

    private List<Msg> status(User u, Conv c) {
        List<Object> mine = svc.myClaims(u);
        if (mine.isEmpty()) {
            return List.of(say("You have no claims yet."), menu(u, c));
        }
        Map<String, Object> v = latest(u, c);
        c.claimId = c.claimId == null ? UUID.fromString(String.valueOf(v.get("id"))) : c.claimId;
        StringBuilder b = new StringBuilder();
        b.append("Claim ").append(v.get("number")).append(" at ").append(v.get("hospital")).append(": ").append(v.get("status")).append(".\n");
        b.append(v.get("nextStep"));
        List<Object> tl = list(v.get("timeline"));
        if (!tl.isEmpty()) {
            b.append("\n\nLatest steps:");
            for (int i = Math.max(0, tl.size() - 3); i < tl.size(); i++) {
                b.append("\n• ").append(((Map<?, ?>) tl.get(i)).get("text"));
            }
        }
        if (v.get("approvedMinor") instanceof Number a) {
            b.append("\n\nApproved amount: ").append(Service.inr(a.longValue())).append('.');
        }
        List<Button> bt = new ArrayList<>();
        if (Boolean.TRUE.equals(v.get("waiting"))) {
            b.append("\n\n").append(openQuestion(v));
            bt.add(new Button("Answer the question", "answer the question"));
        }
        if (mine.size() > 1) {
            b.append("\n\n(You have ").append(mine.size()).append(" claims. This is the latest one.)");
        }
        return List.of(new Msg(b.toString(), bt, Boolean.TRUE.equals(v.get("waiting"))));
    }

    private List<Msg> timing(User u, Conv c) {
        Map<String, Object> v = latest(u, c);
        if (v == null || !Boolean.TRUE.equals(v.get("submitted"))) {
            return List.of(say("Once you submit, you will see each step here. I cannot promise a date for a decision, because a person reviews it, "
                    + "but I will show you our service target for your claim as soon as you submit, and I will message you at every step."), menu(u, c));
        }
        return List.of(say("Our service target for a decision on " + v.get("number") + " is " + day(v.get("targetAt"))
                + ". It is a target, not a promise, because a person reads your documents and may need to ask you something. "
                + "The quickest way to avoid delay is to answer any question from us the same day."));
    }

    private List<Msg> policy(User u, Conv c) {
        Map<String, Object> p = svc.userView(u);
        Map<?, ?> pol = (Map<?, ?>) p.get("policy");
        return List.of(say("Your policy: " + pol.get("number") + " (" + pol.get("employer") + "), cover from " + pol.get("start") + ".\n"
                + "• Sum insured: " + Service.inr(((Number) pol.get("sumInsuredMinor")).longValue()) + "\n"
                + "• Deductible per claim: " + Service.inr(((Number) pol.get("deductibleMinor")).longValue()) + "\n"
                + "Whether a particular treatment is covered is decided by a claims officer against your policy terms, so I cannot say yes or no for a "
                + "specific bill. I can make sure your claim is complete so that decision is not delayed."), menu(u, c));
    }

    private List<Msg> documents(User u, Conv c) {
        if (c.claimId != null) {
            Map<String, Object> v = svc.claimFor(u, c.claimId);
            StringBuilder b = new StringBuilder("For claim " + v.get("number") + ":\n");
            boolean allThere = true;
            for (Object o : list(v.get("checklist"))) {
                Map<?, ?> it = (Map<?, ?>) o;
                boolean present = Boolean.TRUE.equals(it.get("present"));
                allThere &= present;
                b.append(present ? "✓ " : "• still needed: ").append(it.get("label")).append(present ? " (" + it.get("fileName") + ")" : "").append('\n');
            }
            return List.of(new Msg(b.toString().strip(), List.of(), !allThere));
        }
        return List.of(new Msg("For a hospital claim I need two documents: your hospital bill and your discharge summary. Send them with the paperclip "
                + "(PDF, PNG or JPEG, up to 5 MB each) and I will read them and fill in the claim for you. Prescriptions and test reports can be added too.",
                List.of(), true));
    }

    // ------------------------------------------------------------------------------------------------ updates and menu

    private List<Msg> updates(User u, Conv c) {
        List<Msg> out = new ArrayList<>();
        List<Object> notes = svc.notificationsFor(u);
        for (int i = notes.size() - 1; i >= 0; i--) {
            Map<?, ?> n = (Map<?, ?>) notes.get(i);
            UUID id = UUID.fromString(String.valueOf(n.get("id")));
            if (Boolean.TRUE.equals(n.get("read")) || !c.seenNotes.add(id)) {
                continue;
            }
            out.add(say("Update: " + n.get("text")));
        }
        return out;
    }

    private Msg menu(User u, Conv c) {
        List<Button> b = new ArrayList<>();
        Map<String, Object> v = latest(u, c);
        if (v != null && Boolean.TRUE.equals(v.get("waiting"))) {
            b.add(new Button("Answer the question", "answer the question"));
        }
        if (c.claimId != null && draftOpen(u, c)) {
            b.add(new Button("Continue my claim", "continue my claim"));
        } else {
            b.add(new Button("Make a claim", "I want to make a claim"));
        }
        b.add(new Button("Where is my claim?", "status"));
        b.add(new Button("My policy", "my policy"));
        b.add(new Button("What documents do I need?", "what documents do I need"));
        return new Msg(v == null && c.claimId == null ? "What would you like to do?" : "What would you like to do next?", b, false);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private Map<String, Object> latest(User u, Conv c) {
        if (c.claimId != null) {
            try {
                return svc.claimFor(u, c.claimId);
            } catch (ApiException e) {
                c.claimId = null;
            }
        }
        List<Object> mine = svc.myClaims(u);
        if (mine.isEmpty()) {
            return null;
        }
        return svc.claimFor(u, UUID.fromString(String.valueOf(((Map<?, ?>) mine.get(0)).get("id"))));
    }

    private boolean draftOpen(User u, Conv c) {
        try {
            return !Boolean.TRUE.equals(svc.claimFor(u, c.claimId).get("submitted"));
        } catch (ApiException e) {
            return false;
        }
    }

    private boolean waitingForInfo(User u, Conv c) {
        try {
            return Boolean.TRUE.equals(svc.claimFor(u, c.claimId).get("waiting"));
        } catch (ApiException e) {
            return false;
        }
    }

    private static String openQuestion(Map<String, Object> v) {
        for (Object o : list(v.get("infoRequests"))) {
            Map<?, ?> q = (Map<?, ?>) o;
            if (Boolean.TRUE.equals(q.get("open"))) {
                return "The claims officer asks: \"" + q.get("message") + "\"";
            }
        }
        return "";
    }

    private static List<Object> list(Object o) {
        return o instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    private static Msg say(String t) {
        return new Msg(t, List.of(), false);
    }

    private static String firstName(User u) {
        String n = u.name == null ? "" : u.name.strip();
        int sp = n.indexOf(' ');
        return sp > 0 ? n.substring(0, sp) : (n.isEmpty() ? "there" : n);
    }

    /** A clear "no" in any common form. When in doubt the assistant must not act, so this errs towards refusing. */
    private static boolean negates(String m) {
        return has(m, "no", "not", "don't", "dont", "do not", "never", "nope", "nah", "didn't", "cannot", "can't", "won't", "shouldn't", "isn't", "wasn't");
    }

    /** Hesitation or a change of mind: also never treated as agreement. */
    private static boolean hesitates(String m) {
        return has(m, "wait", "hold on", "hold", "later", "maybe", "unsure", "not sure", "perhaps", "changed my mind", "think about", "let me check", "one minute", "one moment");
    }

    private static boolean has(String m, String... words) {
        for (String w : words) {
            if (Pattern.compile("(?<![a-z0-9])" + Pattern.quote(w) + "(?![a-z0-9])").matcher(m).find()) {
                return true;
            }
        }
        return false;
    }

    private static String label(DocumentType t) {
        return switch (t) {
            case MEDICAL_BILL -> "a medical bill";
            case DISCHARGE_SUMMARY -> "a discharge summary";
            case PRESCRIPTION -> "a prescription";
            case DIAGNOSTIC_REPORT -> "a diagnostic report";
            case CLAIM_FORM -> "a claim form";
            case OTHER -> "a document";
        };
    }

    private static String rupees(long minor) {
        return minor % 100 == 0 ? String.valueOf(minor / 100) : String.format(Locale.ROOT, "%.2f", minor / 100.0);
    }

    private static String day(Object iso) {
        return iso == null ? "shown on your claim" : String.valueOf(iso).substring(0, 10);
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static boolean likeName(String a, String b) {
        String x = norm(a);
        String y = norm(b);
        return x.isEmpty() || y.isEmpty() || x.contains(y) || y.contains(x);
    }

    private static boolean sameName(String patient, String member) {
        String[] pt = patient.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]", " ").trim().split("\\s+");
        String m = member.toLowerCase(Locale.ROOT);
        for (String t : pt) {
            if (t.length() > 2 && m.contains(t)) {
                return true; // a shared first or last name is enough to stop us nagging; a person checks the rest
            }
        }
        return false;
    }

    static LocalDate parseDate(String raw) {
        String s = raw == null ? "" : raw.strip().replaceAll("(?<=\\d)(st|nd|rd|th)\\b", "");
        for (DateTimeFormatter f : DATE_FORMATS) {
            try {
                return LocalDate.parse(s, f);
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        return null;
    }

    static String parseAmount(String raw) {
        String s = raw == null ? "" : raw.toLowerCase(Locale.ROOT).replace(",", "");
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d{1,2})?)").matcher(s);
        if (!m.find()) {
            return null;
        }
        String v = m.group(1);
        try {
            return Double.parseDouble(v) > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
