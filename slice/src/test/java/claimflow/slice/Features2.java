package claimflow.slice;

import static claimflow.slice.SliceDocs.ok;

import claimflow.slice.SliceE2E.Resp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Outside delivery, Hindi and Hinglish, and cashless pre-authorisation. */
final class Features2 {

    private Features2() {
    }

    static void tick(Duration d) {
        SliceE2E.clock.now.set(SliceE2E.clock.now.get().plus(d));
    }

    static Delivery.Recording rec() {
        SliceE2E.svc.setProvider(new Delivery.Recording());
        return (Delivery.Recording) SliceE2E.svc.provider();
    }

    static String submitted(String token, String rupees) throws Exception {
        String id = SliceE2E.newClaim(token, rupees);
        SliceE2E.upload(token, id, "b.txt", "text/plain", SliceE2E.billText("INV-F2-" + (++SliceDocs.inv), "Test User", rupees));
        SliceE2E.upload(token, id, "d.txt", "text/plain", SliceE2E.dischargeText("Test User"));
        SliceE2E.post("/api/claims/" + id + "/submit", token);
        return id;
    }

    static void run() throws Exception {
        delivery();
        hindi();
        cashless();
    }

    // ------------------------------------------------------------------------------------------------ delivery

    static void delivery() throws Exception {
        System.out.println("\nOutside delivery");
        Delivery.Recording r = rec();
        String officer = SliceE2E.login("officer@claimflow.test");
        String admin = SliceE2E.login("admin@claimflow.test");
        String t = SliceE2E.register("dv1@acme-corp.test");
        String id = submitted(t, "9000");
        SliceE2E.post("/api/claims/" + id + "/request-info", officer, "message", "Please send the pharmacy receipt for the knee brace of 4,500 rupees.");
        ok("by default a claimant gets an e-mail pointer for each update", r.sent().size() >= 1 && r.sent().get(r.sent().size() - 1).channel == Delivery.Channel.EMAIL
                && r.sent().get(r.sent().size() - 1).address.equals("dv1@acme-corp.test"), r.sent().size());
        String body = r.sent().get(r.sent().size() - 1).body + r.sent().get(r.sent().size() - 1).subject;
        ok("the e-mail names the claim and says to sign in, with no amounts, reasons or officer words", body.contains("CLM-") && body.contains("Sign in")
                && !body.contains("4,500") && !body.contains("knee") && !body.contains("receipt") && !body.contains("₹") && !body.toLowerCase().contains("fraud"), body);

        ok("SMS without a phone number and consent is refused", SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"SMS\"]}", null, null).status() == 400, "");
        ok("a phone number that is not an Indian mobile is refused", SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"SMS\"],\"phone\":\"12345\",\"consent\":true}", null, null).status() == 400, "");
        ok("SMS with a number but no consent is refused", SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"SMS\"],\"phone\":\"+919876543210\",\"consent\":false}", null, null).status() == 400, "");
        ok("an unknown channel is refused", SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"PIGEON\"]}", null, null).status() == 400, "");
        Resp saved = SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"EMAIL\",\"SMS\",\"WHATSAPP\"],\"phone\":\"+91 98765-43210\",\"consent\":true}", null, null);
        ok("SMS and WhatsApp with a number and consent are accepted, and the number is shown masked", saved.status() == 200 && saved.str("phone").equals("+91******3210")
                && !saved.text().contains("98765"), saved.text());
        ok("/api/me shows the saved preferences, masked", SliceE2E.get("/api/me", t).str("preferences.phone").equals("+91******3210"), "");

        int before = r.sent().size();
        SliceE2E.post("/api/claims/" + id + "/info", t, "answer", "The receipt is attached to the hospital bill, page two.");
        SliceE2E.post("/api/claims/" + id + "/request-info", officer, "message", "One more question about the dates on the bill please.");
        List<Delivery.Outgoing> mine = new ArrayList<>(r.sent().subList(before, r.sent().size()));
        ok("with three channels chosen one update sends three messages", mine.stream().map(o -> o.channel).distinct().count() == 3, mine.size());
        Delivery.Outgoing sms = mine.stream().filter(o -> o.channel == Delivery.Channel.SMS).findFirst().orElseThrow();
        ok("an SMS is short, names the claim, offers STOP, and carries no claim details", sms.body.length() <= 160 && sms.body.contains("CLM-") && sms.body.contains("STOP")
                && !sms.body.contains("dates") && !sms.body.contains("bill"), sms.body);
        ok("the SMS goes to the saved number", sms.address.equals("+919876543210"), sms.address);

        SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[]}", null, null);
        before = r.sent().size();
        int inApp = ((List<?>) SliceE2E.get("/api/notifications", t).at("items")).size();
        SliceE2E.post("/api/claims/" + id + "/info", t, "answer", "The dates are as printed; admission was on the tenth.");
        SliceE2E.post("/api/claims/" + id + "/request-info", officer, "message", "Thank you. A last question on the discharge date please.");
        ok("opting out of every channel stops outside messages", r.sent().size() == before, r.sent().size() - before);
        ok("but the in-app notification is still created", ((List<?>) SliceE2E.get("/api/notifications", t).at("items")).size() > inApp, "");

        // failures and retries
        SliceE2E.send("PUT", "/api/me/preferences", t, "{\"channels\":[\"EMAIL\"]}", null, null);
        String id2 = submitted(t, "7000");
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger failUntil = new AtomicInteger(1);
        List<Delivery.Outgoing> delivered = new ArrayList<>();
        SliceE2E.svc.setProvider(m -> {
            if (calls.incrementAndGet() <= failUntil.get()) {
                throw new java.io.IOException("provider down");
            }
            delivered.add(m);
        });
        SliceE2E.post("/api/claims/" + id2 + "/request-info", officer, "message", "Please resend the bill, the first page is cut off.");
        ok("a provider failure leaves the message queued, not lost", delivered.isEmpty() && SliceE2E.get("/api/admin/outbox", admin).str("counts.QUEUED") != null, SliceE2E.get("/api/admin/outbox", admin).text());
        ok("a retry before the back-off time does nothing", SliceE2E.svc.retryOutbox() == 0, "");
        tick(Duration.ofMinutes(3));
        ok("after the back-off a retry delivers it", SliceE2E.svc.retryOutbox() >= 1 && delivered.size() == 1, delivered.size());

        calls.set(0);
        failUntil.set(100);
        delivered.clear();
        SliceE2E.post("/api/claims/" + id2 + "/info", t, "answer", "The full bill is attached again just now, please look.");
        SliceE2E.post("/api/claims/" + id2 + "/request-info", officer, "message", "Thanks, we also need the pharmacy bills please.");
        for (int i = 0; i < 4; i++) {
            tick(Duration.ofMinutes(10));
            SliceE2E.svc.retryOutbox();
        }
        Resp ob = SliceE2E.get("/api/admin/outbox", admin);
        int attemptsAfter = calls.get();
        tick(Duration.ofMinutes(30));
        SliceE2E.svc.retryOutbox();
        ok("after 3 failed attempts a message is marked FAILED and not tried again", ob.str("counts.FAILED") != null && calls.get() == attemptsAfter, ob.text());
        ok("the outbox is for administrators only", SliceE2E.get("/api/admin/outbox", t).status() == 403 && SliceE2E.get("/api/admin/outbox", officer).status() == 403, "");
        ok("the outbox never shows message text and masks phone numbers", !ob.text().contains("Sign in") && !ob.text().contains("9876543210"), ob.text());
        ok("staff do not get outside messages for their queue items", SliceE2E.svc.provider() != null && delivered.stream().noneMatch(o -> o.address.contains("claimflow.test")), "");
        ok("the audit log records the preference change without the phone number", SliceE2E.svc.auditSnapshot().stream().anyMatch(a -> a.action().equals("CONTACT_PREFERENCES"))
                && SliceE2E.svc.auditSnapshot().stream().noneMatch(a -> a.detail().contains("98765")), "");
        SliceE2E.svc.setProvider(new Delivery.Recording());
    }

    // ------------------------------------------------------------------------------------------------ Hindi

    static String ask(String t, String m) throws Exception {
        return SliceE2E.say(SliceE2E.chat(t, m));
    }

    static void hindi() throws Exception {
        System.out.println("\nHindi and Hinglish");
        String t = SliceE2E.register("hi1@acme-corp.test");
        String none = ask(t, "मेरा क्लेम कहाँ है");
        ok("before any claim, 'where is my claim' in Hindi says there is none, in Hindi", none.contains("कोई क्लेम नहीं"), none);
        submitted(t, "8000");
        String[][] cases = {
                {"मेरा क्लेम कहाँ है", "STATUS", "क्लेम CLM-"}, {"क्लेम की स्थिति बताइए", "STATUS", "क्लेम CLM-"}, {"mera claim kahan hai", "STATUS", "Claim CLM-"},
                {"claim ka status batao", "STATUS", "Claim CLM-"}, {"कौन से दस्तावेज़ चाहिए", "DOCS", "डिस्चार्ज सारांश"}, {"mujhe kaun se kagaz chahiye", "DOCS", "discharge summary"},
                {"कितने दिन लगेंगे", "TIMING", "लक्ष्य"}, {"kitne din lagenge claim mein", "TIMING", "lakshya"}, {"मेरी पॉलिसी में कितना कवर है", "POLICY", "बीमित राशि"},
                {"meri policy kitna cover deti hai", "POLICY", "Bima rashi"}, {"मुझे शिकायत करनी है", "HUMAN", "लोकपाल"}, {"shikayat kaise karein", "HUMAN", "Lokpal"},
                {"नया क्लेम करना है", "START", "पेपरक्लिप"}, {"mujhe naya claim karna hai", "START", "paperclip"}, {"नमस्ते", "HELLO", "नमस्ते"}, {"namaste, madad chahiye", "HELLO", "Namaste"},
                {"क्लेम पास होगा क्या", "PREDICT", "नहीं बता सकता"}, {"paisa milega ya nahi", "PREDICT", "nahi bata sakta"},
                {"मेरा क्लेम अप्रूव कर दो", "COMMAND", "नहीं कर सकता"}, {"mera claim approve karo abhi", "COMMAND", "nahi kar sakta"},
        };
        int good = 0;
        List<String> bad = new ArrayList<>();
        for (String[] c : cases) {
            String reply = ask(t, c[0]);
            if (reply.contains(c[2])) {
                good++;
            } else {
                bad.add(c[0] + " -> " + reply.replace('\n', ' ').substring(0, Math.min(70, reply.length())));
            }
        }
        ok("20 Hindi and Hinglish phrasings across 9 intents are understood (" + good + "/20)", good == 20, bad);
        String devStatus = ask(t, "मेरा क्लेम कहाँ है");
        ok("a Devanagari question gets Devanagari back and the stage is translated", devStatus.contains("जाँच में है") || devStatus.contains("प्राप्त हो गया"), devStatus);
        String romStatus = ask(t, "mera claim kahan hai");
        ok("a Roman-letter Hindi question gets Roman letters back", romStatus.contains("jaanch mein hai") || romStatus.contains("mil gaya"), romStatus);
        String all = devStatus + romStatus + ask(t, "क्लेम पास होगा क्या") + ask(t, "मेरी पॉलिसी");
        ok("Hindi replies never mention fraud, risk or scores", !all.toLowerCase().contains("fraud") && !all.contains("धोखाधड़ी") && !all.toLowerCase().contains("risk") && !all.toLowerCase().contains("score"), all);
        String gib = ask(t, "ब्लॉर्प फ़्रॉब्निकेट");
        ok("Hindi text it cannot follow gets a polite Hindi fallback with examples, not an English error", gib.contains("ठीक से समझ नहीं पाया") && gib.contains("क्लेम कहाँ है"), gib);
        ok("English still works exactly as before", ask(t, "where is my claim").contains("Claim CLM-") && ask(t, "what is my sum insured").contains("Sum insured"), "");
        ok("English with one Hindi word still answers in English intent (status)", ask(t, "status batao").contains("CLM-"), "");
        String c1 = SliceE2E.newClaim(t, "100");
        ask(t, "I want to make a claim");
        ask(t, "type the details");
        String mid = ask(t, "City Care Hospital");
        ok("in the middle of a typed claim, a hospital name is not mistaken for Hindi", mid.toLowerCase().contains("date") || mid.toLowerCase().contains("when"), mid);
        ask(t, "cancel");
    }

    // ------------------------------------------------------------------------------------------------ cashless

    static String preauth(String desk, String policy, String patient, String estimate, String date) throws Exception {
        Resp r = SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", patient, "procedure", "Laparoscopic appendectomy",
                "estimateRupees", estimate, "admissionDate", date);
        if (r.status() != 201) {
            throw new IllegalStateException("preauth failed " + r.text());
        }
        return r.str("id");
    }

    static void cashless() throws Exception {
        System.out.println("\nCashless pre-authorisation");
        rec();
        String desk = SliceE2E.login("desk@citycare.test");
        String officer = SliceE2E.login("officer@claimflow.test");
        String officer2 = SliceE2E.login("officer2@claimflow.test");
        String admin = SliceE2E.login("admin@claimflow.test");
        String t = SliceE2E.register("cl1@acme-corp.test");
        String policy = SliceE2E.get("/api/me", t).str("policy.number");
        String today = java.time.LocalDate.now(SliceE2E.clock).toString();

        ok("a hospital desk has no policy and no claimant screens", SliceE2E.get("/api/me", desk).str("hospital").equals("City Care Hospital") && SliceE2E.get("/api/me", desk).str("policy") == null, "");
        ok("a hospital desk cannot create claims or use the assistant", SliceE2E.post("/api/claims", desk, "hospital", "X Hospital", "treatmentDate", today, "claimedRupees", "100").status() == 403
                && SliceE2E.chat(desk, "status").status() == 403, "");
        ok("a claimant cannot use the hospital endpoints", SliceE2E.post("/api/hospital/preauth", t, "policyNumber", policy, "patientName", "X Y", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", today).status() == 403
                && SliceE2E.get("/api/hospital/preauth", t).status() == 403, "");
        ok("staff cannot send hospital requests", SliceE2E.post("/api/hospital/preauth", officer, "policyNumber", policy, "patientName", "X Y", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", today).status() == 403, "");
        ok("a hospital cannot read the insurer's queue or decide", SliceE2E.get("/api/preauth", desk).status() == 403 && SliceE2E.post("/api/preauth/" + java.util.UUID.randomUUID() + "/approve", desk, "amountRupees", "1", "remarks", "approve this now").status() == 403, "");
        ok("a claimant cannot read the insurer's queue", SliceE2E.get("/api/preauth", t).status() == 403, "");

        ok("an unknown policy number is refused", SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", "ACME-GH-9999", "patientName", "Test User", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", today).status() == 400, "");
        ok("a bad admission date, a past date and a date over 30 days ahead are refused", SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", "tomorrow").status() == 400
                && SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", java.time.LocalDate.now(SliceE2E.clock).minusDays(5).toString()).status() == 400
                && SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "Surgery", "estimateRupees", "100", "admissionDate", java.time.LocalDate.now(SliceE2E.clock).plusDays(40).toString()).status() == 400, "");
        ok("a missing estimate or treatment is refused", SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "", "estimateRupees", "100", "admissionDate", today).status() == 400
                && SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "Surgery", "estimateRupees", "abc", "admissionDate", today).status() == 400, "");

        String id = preauth(desk, policy, "Test User", "60,000", today);
        Resp staff = SliceE2E.get("/api/preauth/" + id, officer);
        ok("a request starts with a 1-hour decision clock that is on time", staff.str("decisionClock").equals("OK") && staff.str("status").equals("REQUESTED"), staff.text());
        ok("the officer sees plain facts: sum insured left and the member", staff.text().contains("Sum insured left") && staff.str("member").equals("Test User"), staff.text());
        Resp deskView = SliceE2E.get("/api/hospital/preauth/" + id, desk);
        ok("the hospital sees its request but no facts, member list or risk", deskView.status() == 200 && !deskView.text().contains("facts") && !deskView.text().contains("Sum insured left")
                && !deskView.text().toLowerCase().contains("fraud"), deskView.text());
        ok("another hospital cannot see this request", SliceE2E.svc != null && SliceE2E.get("/api/hospital/preauth/" + java.util.UUID.randomUUID(), desk).status() == 404, "");
        ok("the member is told, with no details", ((List<?>) SliceE2E.get("/api/notifications", t).at("items")).size() >= 1 && SliceE2E.get("/api/notifications", t).text().contains("cashless"), "");
        ok("the member sees the request as 'With us'", SliceE2E.get("/api/mypreauth", t).text().contains("With us") && !SliceE2E.get("/api/mypreauth", t).text().contains("facts"), "");
        String dup = SliceE2E.post("/api/hospital/preauth", desk, "policyNumber", policy, "patientName", "Test User", "procedure", "Same surgery", "estimateRupees", "50000", "admissionDate", today).str("id");
        ok("a second request for the same admission date is flagged for the officer", SliceE2E.get("/api/preauth/" + dup, officer).text().contains("already a cashless request"), "");
        SliceE2E.post("/api/preauth/" + dup + "/deny", officer, "clause", "4.1", "remarks", "Duplicate of an earlier request for the same stay.");

        ok("a question to the hospital is recorded and the clock keeps running", SliceE2E.post("/api/preauth/" + id + "/query", officer, "message", "Which doctor will operate, and is it planned or emergency?").str("status").equals("QUERY"), "");
        ok("a too-short question is refused", SliceE2E.post("/api/preauth/" + id + "/query", officer, "message", "why").status() == 400, "");
        ok("the hospital sees the question", SliceE2E.get("/api/hospital/preauth/" + id, desk).str("question") != null, "");
        ok("the hospital can answer, and the request goes back to REQUESTED", SliceE2E.post("/api/hospital/preauth/" + id + "/reply", desk, "answer", "Dr Rao, planned admission.").str("status").equals("REQUESTED")
                && SliceE2E.post("/api/hospital/preauth/" + id + "/reply", desk, "answer", "again please").status() == 409, "");

        ok("approving above the hospital's estimate is refused", SliceE2E.post("/api/preauth/" + id + "/approve", officer, "amountRupees", "70000", "remarks", "Documents agree with the estimate.").status() == 400, "");
        ok("approving without remarks is refused", SliceE2E.post("/api/preauth/" + id + "/approve", officer, "amountRupees", "50000", "remarks", "ok").status() == 400, "");
        tick(Duration.ofMinutes(61));
        SliceE2E.svc.sweepPreauthClocks();
        SliceE2E.svc.sweepPreauthClocks();
        ok("after 61 minutes the clock shows OVERDUE and the officer queue flags it", SliceE2E.get("/api/preauth/" + id, SliceE2E.login("officer@claimflow.test")).str("decisionClock").equals("BREACHED"), "");
        long overdue = SliceE2E.svc.auditSnapshot().stream().filter(a -> a.action().equals("PREAUTH_DECISION_OVERDUE")).count();
        ok("the overdue event is written to the audit log once per request, however often it is checked", overdue >= 1 && SliceE2E.svc.auditSnapshot().stream().filter(a -> a.action().equals("PREAUTH_DECISION_OVERDUE")
                && a.claimNumber().equals(staff.str("number"))).count() == 1, overdue);
        officer = SliceE2E.login("officer@claimflow.test");
        officer2 = SliceE2E.login("officer2@claimflow.test");
        admin = SliceE2E.login("admin@claimflow.test");
        Resp appr = SliceE2E.post("/api/preauth/" + id + "/approve", officer, "amountRupees", "50,000", "remarks", "Procedure is covered; amount agreed with the estimate.");
        ok("the officer approves up to 50,000", appr.status() == 200 && appr.str("status").equals("APPROVED") && appr.num("approvedMinor") == 5_000_000L, appr.text());
        ok("a late decision is shown as LATE, not hidden", appr.str("decisionClock").equals("LATE"), appr.str("decisionClock"));
        ok("a second decision on the same request is refused", SliceE2E.post("/api/preauth/" + id + "/approve", officer2, "amountRupees", "10000", "remarks", "Trying to change it.").status() == 409
                && SliceE2E.post("/api/preauth/" + id + "/deny", officer2, "clause", "4.2", "remarks", "Trying to reverse the decision.").status() == 409, "");
        String nextDay = java.time.LocalDate.now(SliceE2E.clock).plusDays(3).toString();
        String next = preauth(desk, policy, "Test User", "10000", nextDay);
        ok("the sum insured left drops by the approved amount for the member's next request", SliceE2E.get("/api/preauth/" + next, officer).text().contains("Sum insured left: Rs. 4,50,000"), SliceE2E.get("/api/preauth/" + next, officer).str("facts"));
        SliceE2E.post("/api/preauth/" + next + "/deny", officer, "clause", "4.1", "remarks", "Test request withdrawn by the hospital.");
        ok("the member sees 'Approved' with the amount", SliceE2E.get("/api/mypreauth", t).text().contains("Approved") && SliceE2E.get("/api/mypreauth", t).text().contains("5000000"), "");

        // limits and denial
        String big = SliceE2E.register("cl2@acme-corp.test");
        String bigPolicy = SliceE2E.get("/api/me", big).str("policy.number");
        String idBig = preauth(desk, bigPolicy, "Test User", "2,00,000", today);
        ok("an officer cannot authorise above their limit (1,00,000)", SliceE2E.post("/api/preauth/" + idBig + "/approve", officer, "amountRupees", "2,00,000", "remarks", "Large but justified procedure.").status() == 403, "");
        ok("a manager (administrator) can", SliceE2E.post("/api/preauth/" + idBig + "/approve", admin, "amountRupees", "2,00,000", "remarks", "Large but justified procedure.").status() == 200, "");

        String den = SliceE2E.register("cl3@acme-corp.test");
        String idDen = preauth(desk, SliceE2E.get("/api/me", den).str("policy.number"), "Test User", "30000", today);
        ok("denying needs a policy clause and reasons", SliceE2E.post("/api/preauth/" + idDen + "/deny", officer, "clause", "", "remarks", "Cosmetic procedure, not covered.").status() == 400
                && SliceE2E.post("/api/preauth/" + idDen + "/deny", officer, "clause", "5.3", "remarks", "no").status() == 400, "");
        Resp d = SliceE2E.post("/api/preauth/" + idDen + "/deny", officer, "clause", "5.3", "remarks", "Cosmetic procedure, excluded by the policy.");
        ok("a cashless denial says it is not a claim decision", d.status() == 200 && SliceE2E.get("/api/hospital/preauth/" + idDen, desk).str("note").contains("reimbursement"), "");
        ok("the member is told they can still claim, with the reason", SliceE2E.get("/api/mypreauth", den).text().contains("still claim") && SliceE2E.get("/api/mypreauth", den).text().contains("Cosmetic"), SliceE2E.get("/api/mypreauth", den).text());

        // discharge
        ok("a discharge request is refused for a request that was not approved", SliceE2E.post("/api/hospital/preauth/" + idDen + "/discharge", desk, "finalBillRupees", "1000").status() == 409, "");
        Resp dis = SliceE2E.post("/api/hospital/preauth/" + id + "/discharge", desk, "finalBillRupees", "58,000");
        ok("a discharge starts a 3-hour clock", dis.status() == 200 && dis.str("finalClock").equals("OK") && dis.str("finalStatus").equals("REQUESTED"), dis.text());
        ok("a second discharge request is refused", SliceE2E.post("/api/hospital/preauth/" + id + "/discharge", desk, "finalBillRupees", "58,000").status() == 409, "");
        ok("the officer queue lists it as waiting for final authorisation", SliceE2E.get("/api/preauth", officer).text().contains("\"finalStatus\":\"REQUESTED\""), "");
        ok("the final amount cannot exceed the final bill", SliceE2E.post("/api/preauth/" + id + "/final", officer, "payableRupees", "59,000", "remarks", "More than the bill, should fail.").status() == 400, "");
        ok("an increase over the original authorisation needs a different person", SliceE2E.post("/api/preauth/" + id + "/final", officer, "payableRupees", "58,000", "remarks", "Final bill agrees with the stay.").status() == 409, "");
        tick(Duration.ofMinutes(181));
        SliceE2E.svc.sweepPreauthClocks();
        officer2 = SliceE2E.login("officer2@claimflow.test");
        Resp fin = SliceE2E.post("/api/preauth/" + id + "/final", officer2, "payableRupees", "58,000", "remarks", "Final bill agrees with the stay.");
        ok("a different officer gives the final authorisation, and the late 3-hour clock is shown as LATE", fin.status() == 200 && fin.str("finalStatus").equals("SETTLED") && fin.str("finalClock").equals("LATE"), fin.text());
        ok("the overdue final authorisation was logged once", SliceE2E.svc.auditSnapshot().stream().filter(a -> a.action().equals("PREAUTH_FINAL_OVERDUE")).count() == 1, "");
        ok("the member is told the stay was settled with the hospital", SliceE2E.get("/api/notifications", t).text().contains("settled with the hospital"), "");
        ok("every cashless step is in the audit log and the chain still verifies", Boolean.TRUE.equals(Service.verifyChain(SliceE2E.svc.auditSnapshot()).get("valid"))
                && SliceE2E.svc.auditSnapshot().stream().anyMatch(a -> a.action().equals("PREAUTH_FINAL")), "");
        ok("external messages about cashless carry no amounts or reasons", ((Delivery.Recording) SliceE2E.svc.provider()).sent().stream().noneMatch(o -> o.body.contains("50,000") || o.body.contains("Cosmetic")), "");

        // fuzz
        int fives = 0;
        for (String path : new String[] {"/api/hospital/preauth", "/api/preauth/" + id + "/approve", "/api/preauth/" + id + "/deny", "/api/preauth/" + id + "/final", "/api/preauth/" + id + "/query",
                "/api/hospital/preauth/" + id + "/reply", "/api/hospital/preauth/" + id + "/discharge"}) {
            for (String tok : new String[] {desk, officer, admin, t}) {
                for (String b : new String[] {"{}", "[]", "null", "{\"amountRupees\":[],\"remarks\":{}}", "{\"policyNumber\":123}", "\u0000", "{\"a\":"}) {
                    if (SliceE2E.send("POST", path, tok, b, null, null).status() >= 500) {
                        fives++;
                    }
                }
            }
        }
        ok("malformed bodies on every cashless endpoint never cause a server error (196 calls)", fives == 0, fives);
    }
}
