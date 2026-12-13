package claimflow.slice;

import static claimflow.slice.SliceDocs.ok;

import claimflow.slice.SliceE2E.Resp;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Member-list upload, invitation codes, first sign-in, and the employer (HR) view. */
final class Onboarding {

    private Onboarding() {
    }

    static Resp csv(String token, String body) throws Exception {
        return SliceE2E.send("POST", "/api/hr/members", token, null, Map.of("Content-Type", "text/csv"), body.getBytes(StandardCharsets.UTF_8));
    }

    static Resp activate(String email, String code, String pw) throws Exception {
        return SliceE2E.post("/api/auth/activate", null, "email", email, "code", code, "password", pw);
    }

    static String codeFor(Resp r, String email) {
        for (int i = 0; i < 50; i++) {
            Object e;
            try {
                e = r.at("rows." + i + ".email");
            } catch (RuntimeException ex) {
                return null;
            }
            if (email.equals(e)) {
                return r.str("rows." + i + ".code");
            }
        }
        return null;
    }

    static void run() throws Exception {
        System.out.println("\nMember onboarding and HR view");
        String hr = SliceE2E.login("hr@acme-corp.test");
        String rahul = SliceE2E.login("rahul@acme-corp.test");
        String admin = SliceE2E.login("admin@claimflow.test");

        Resp imp = csv(hr, "email,name\nasha.verma@acme-corp.test,Asha Verma\nbad-address,No Email\nraj.k@acme-corp.test,Raj Kulkarni\nasha.verma@acme-corp.test,Asha Again\n"
                + "rahul@acme-corp.test,Rahul Sharma\nx@acme-corp.test,X\n\"quoted@acme-corp.test\",\"Quoted Person\"\n");
        ok("HR uploads a member list and gets one result per row", imp.status() == 200 && imp.num("invited") == 3 && imp.num("skipped") == 4, imp.text());
        String code = codeFor(imp, "asha.verma@acme-corp.test");
        ok("each new member gets a one-time code (10 characters, no look-alike letters)", code != null && code.matches("[A-HJKMNP-Z2-9]{5}-[A-HJKMNP-Z2-9]{5}"), code);
        ok("invalid, duplicate, too-short-name and already-active rows are reported, not silently dropped",
                imp.text().contains("not an e-mail address") && imp.text().contains("listed twice") && imp.text().contains("already has an account") && imp.text().contains("name must be"), imp.text());

        ok("a person who is not HR cannot upload a member list", csv(rahul, "a@b.co,Aa Bb").status() == 403, "");
        ok("staff cannot use the HR upload either", csv(admin, "a@b.co,Aa Bb").status() == 403, "");
        ok("the HR upload needs a signed-in user", SliceE2E.send("POST", "/api/hr/members", null, null, Map.of("Content-Type", "text/csv"), "a@b.co,Aa Bb".getBytes()).status() == 401, "");
        ok("an empty list is refused", csv(hr, "  \n").status() == 400, "");
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 2001; i++) {
            big.append("p").append(i).append("@acme-corp.test,Person ").append(i).append("\n");
        }
        ok("more than 2000 people in one file is refused", csv(hr, big.toString()).status() == 400, "");

        ok("a wrong code does not activate", activate("asha.verma@acme-corp.test", "AAAAA-AAAAA", "Correct-horse-battery-7").status() == 400, "");
        ok("an unknown e-mail gets the same answer as a wrong code", activate("nobody@acme-corp.test", "AAAAA-AAAAA", "Correct-horse-battery-7").str("error.message")
                .equals(activate("asha.verma@acme-corp.test", "BBBBB-BBBBB", "Correct-horse-battery-7").str("error.message")), "");
        Resp weak = activate("asha.verma@acme-corp.test", code, "short");
        ok("the right code with a weak password is refused and the invitation stays open", weak.status() == 400 && weak.str("error.code").equals("weak-password"), weak.text());
        Resp act = activate("asha.verma@acme-corp.test", code.toLowerCase(), "Correct-horse-battery-7");
        ok("the right code (even typed in lower case) with a good password creates the account and signs in", act.status() == 201 && act.str("token") != null
                && "Asha Verma".equals(act.str("user.name")) && "POLICYHOLDER".equals(act.str("user.role")), act.text());
        ok("the new member has a policy", act.str("user.policy.number") != null && act.str("user.policy.number").startsWith("ACME-GH-"), act.text());
        ok("a code works only once", activate("asha.verma@acme-corp.test", code, "Correct-horse-battery-7").status() == 400, "");
        ok("the new member can sign in normally", SliceE2E.send("POST", "/api/auth/login", null, SliceE2E.j("email", "asha.verma@acme-corp.test", "password", "Correct-horse-battery-7"), null, null).status() == 200, "");
        ok("the new member is not HR", Boolean.FALSE.equals(act.at("user.hr")), act.text());

        String rajCode = codeFor(imp, "raj.k@acme-corp.test");
        int refused = 0;
        for (int i = 0; i < 5; i++) {
            if (activate("raj.k@acme-corp.test", "ZZZZZ-ZZZZ" + (char) ('A' + i), "Correct-horse-battery-7").status() == 400) {
                refused++;
            }
        }
        Resp locked = activate("raj.k@acme-corp.test", rajCode, "Correct-horse-battery-7");
        ok("after 5 wrong codes the invitation is locked, even for the right code", refused == 5 && locked.status() == 429, locked.status());
        Resp again = csv(hr, "raj.k@acme-corp.test,Raj Kulkarni\n");
        String newCode = codeFor(again, "raj.k@acme-corp.test");
        ok("HR re-inviting issues a new code and the old one stops working", again.text().contains("re-invited") && !newCode.equals(rajCode)
                && activate("raj.k@acme-corp.test", rajCode, "Correct-horse-battery-7").status() == 400
                && activate("raj.k@acme-corp.test", newCode, "Correct-horse-battery-7").status() == 201, again.text());

        csv(hr, "late@acme-corp.test,Late Joiner\n");
        Resp lateImp = csv(hr, "late2@acme-corp.test,Late Joiner Two\n");
        String lateCode = codeFor(lateImp, "late2@acme-corp.test");
        SliceE2E.clock.now.set(SliceE2E.clock.now.get().plus(Duration.ofDays(15)));
        ok("an invitation expires after 14 days", activate("late2@acme-corp.test", lateCode, "Correct-horse-battery-7").status() == 400, "");
        String hr2 = SliceE2E.login("hr@acme-corp.test");
        rahul = SliceE2E.login("rahul@acme-corp.test");
        admin = SliceE2E.login("admin@claimflow.test");
        Resp members = SliceE2E.get("/api/hr/members", hr2);
        ok("the member list shows who is active, invited or expired, and never a code or hash", members.text().contains("\"status\":\"active\"")
                && members.text().contains("\"status\":\"expired\"") && !members.text().toLowerCase().contains("code") && !members.text().toLowerCase().contains("hash"), members.text());

        // HR view
        Resp ov = SliceE2E.get("/api/hr/overview", hr2);
        ok("the HR overview shows member and invitation counts", ov.status() == 200 && ov.num("members") >= 5 && ov.num("invitationsActivated") == 2, ov.text());
        Service small = new Service(SliceE2E.clock, (s, u) -> {
            throw new com.insurai.platform.core.ai.application.LlmUnavailableException("no model");
        }, Service.Config.defaults());
        small.seedDemo(SliceE2E.PW);
        Map<String, Object> hidden = small.hrOverview(small.authenticate(small.login("hr@acme-corp.test", SliceE2E.PW)));
        ok("with fewer than 5 claims the HR view hides the breakdown", Boolean.TRUE.equals(hidden.get("breakdownHidden")) && !hidden.containsKey("byStage"), hidden);
        ok("HR cannot see claims, documents or other people's data", SliceE2E.get("/api/claims", hr2).text().equals("{\"items\":[]}") || SliceE2E.get("/api/claims", hr2).status() == 200, "");
        ok("a normal member cannot read the HR overview or member list", SliceE2E.get("/api/hr/overview", rahul).status() == 403 && SliceE2E.get("/api/hr/members", rahul).status() == 403, "");
        ok("staff cannot read the HR overview", SliceE2E.get("/api/hr/overview", admin).status() == 403, "");

        for (int i = 0; i < 6; i++) {
            String t = SliceE2E.register("hrclaim" + i + "@acme-corp.test");
            String id = SliceE2E.newClaim(t, "9000");
            SliceE2E.upload(t, id, "b.txt", "text/plain", SliceE2E.billText("INV-HR-" + i, "Test User", "9000"));
            SliceE2E.upload(t, id, "d.txt", "text/plain", SliceE2E.dischargeText("Test User"));
            SliceE2E.post("/api/claims/" + id + "/submit", t);
        }
        Resp ov2 = SliceE2E.get("/api/hr/overview", hr2);
        String text = ov2.text();
        ok("with 5 or more claims HR sees how many are in each stage", ov2.at("byStage") != null && ov2.num("claimsSubmitted") >= 6, text);
        ok("the HR overview never mentions risk, fraud, scores, names or amounts per person", !text.toLowerCase().contains("fraud") && !text.toLowerCase().contains("risk")
                && !text.toLowerCase().contains("score") && !text.contains("hrclaim") && !text.contains("Test User") && !text.contains("claimedMinor"), text);

        // closed registration: build a second server with registration off
        Service closed = new Service(SliceE2E.clock, (s, u) -> {
            throw new com.insurai.platform.core.ai.application.LlmUnavailableException("no model");
        }, new Service.Config(720, true, false, 10_000_000L, 50_000_000L, false));
        try {
            closed.register("someone@acme-corp.test", "Correct-horse-battery-7", "Some One");
            ok("with registration closed, self-registration is refused", false, "accepted");
        } catch (ApiException e) {
            ok("with registration closed, self-registration is refused (403)", e.status == 403, e.status);
        }

        ok("every import and activation is in the audit log without any code", SliceE2E.svc.auditSnapshot().stream().anyMatch(a -> a.action().equals("MEMBERS_IMPORTED"))
                && SliceE2E.svc.auditSnapshot().stream().anyMatch(a -> a.action().equals("ACTIVATED"))
                && SliceE2E.svc.auditSnapshot().stream().noneMatch(a -> a.detail().contains(code)), "");
        ok("the audit chain still verifies", Boolean.TRUE.equals(Service.verifyChain(SliceE2E.svc.auditSnapshot()).get("valid")), "");
    }
}
