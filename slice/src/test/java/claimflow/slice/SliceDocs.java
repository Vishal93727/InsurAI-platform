package claimflow.slice;

import claimflow.slice.SliceE2E.Resp;
import com.insurai.platform.core.ai.application.LlmUnavailableException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/** Tests for the document-level checks and for member onboarding with the HR view. Run with scripts/slice/features.sh. */
public final class SliceDocs {

    static int passed;
    static final List<String> failures = new ArrayList<>();
    static String officer;
    static int mail;
    static int inv = 9000;

    static void ok(String name, boolean cond, Object detail) {
        if (cond) {
            passed++;
            System.out.println("  ok   " + name);
        } else {
            failures.add(name);
            System.out.println("  FAIL " + name + "   [" + detail + "]");
        }
    }

    static String reg() throws Exception {
        return SliceE2E.register("df" + (++mail) + "@acme-corp.test");
    }

    static Resp submitDocs(String token, String rupees, byte[]... docs) throws Exception {
        String id = SliceE2E.newClaim(token, rupees);
        int i = 0;
        for (byte[] d : docs) {
            String type = d.length > 4 && d[0] == '%' ? "application/pdf" : d.length > 4 && (d[0] & 0xff) == 0x89 ? "image/png"
                    : d.length > 4 && (d[0] & 0xff) == 0xff ? "image/jpeg" : "text/plain";
            String ext = type.equals("application/pdf") ? ".pdf" : type.equals("image/png") ? ".png" : type.equals("image/jpeg") ? ".jpg" : ".txt";
            SliceE2E.upload(token, id, "doc" + (++i) + ext, type, d);
        }
        Resp s = SliceE2E.post("/api/claims/" + id + "/submit", token);
        if (s.status() != 200) {
            throw new IllegalStateException("submit failed " + s.text());
        }
        return SliceE2E.get("/api/claims/" + id, officer);
    }

    static byte[] bill(String invoice, String patient, String lines) {
        return ("ABC Hospital\n12, MG Road, Mumbai 400001\nTAX INVOICE\nInvoice No: " + invoice + "\nBill Date: 12-10-2026\nPatient Name: " + patient
                + "\nAdmission Date: 10-10-2026\nDischarge Date: 12-10-2026\n" + lines).getBytes(StandardCharsets.UTF_8);
    }

    static boolean has(Resp v, String code) {
        return v.text().contains("\"code\":\"" + code + "\"");
    }

    static byte[] patchPdf(byte[] pdf, String from, String to) {
        String s = new String(pdf, StandardCharsets.ISO_8859_1);
        if (from.length() != to.length()) {
            throw new IllegalArgumentException("same length only");
        }
        return s.replace(from, to).getBytes(StandardCharsets.ISO_8859_1);
    }

    static BufferedImage picture(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 40; i++) {
            g.setColor(new Color(r.nextInt(120), r.nextInt(120), r.nextInt(120)));
            g.fillRect(r.nextInt(w - 20), r.nextInt(h - 10), 10 + r.nextInt(w / 3), 4 + r.nextInt(h / 12));
        }
        g.dispose();
        return img;
    }

    static byte[] encode(BufferedImage img, String fmt) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        ImageIO.write(img, fmt, o);
        return o.toByteArray();
    }

    static BufferedImage scaled(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    static String json(String s) {
        return s;
    }

    public static void main(String[] args) throws Exception {
        SliceE2E.clock = new SliceE2E.MutableClock();
        SliceE2E.svc = new Service(SliceE2E.clock, (s, u) -> {
            throw new LlmUnavailableException("no model");
        }, Service.Config.defaults());
        SliceE2E.svc.seedDemo(SliceE2E.PW);
        Api api = new Api(SliceE2E.svc, Path.of("slice/web"));
        SliceE2E.base = "http://127.0.0.1:" + api.start(0, "127.0.0.1");
        SliceE2E.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        officer = SliceE2E.login("officer@claimflow.test");
        try {
            documentChecks();
            Onboarding.run();
            Features2.run();
        } catch (Throwable t) {
            t.printStackTrace();
            failures.add("crashed: " + t);
        } finally {
            api.stop();
        }
        System.out.println("\n" + passed + " checks passed, " + failures.size() + " failed");
        if (!failures.isEmpty()) {
            failures.forEach(f -> System.out.println("  FAILED: " + f));
            System.exit(1);
        }
        System.exit(0);
    }

    static void documentChecks() throws Exception {
        System.out.println("Document checks");
        byte[] sampleBill = SliceE2E.sample("hospital-bill-INV-2026-001.pdf");
        byte[] sampleDischarge = SliceE2E.sample("discharge-summary.pdf");

        Resp clean = submitDocs(reg(), "45000", sampleBill, sampleDischarge);
        ok("clean real PDFs: no document warnings", !clean.text().contains("\"severity\":\"WARNING\"") || clean.str("documentChecks").equals("[]"), clean.str("documentChecks"));

        String lines = "Room charges (2 days)      Rs. 8,000.00\nSurgeon fees               Rs. 25,000.00\nMedicines                  Rs. 7,000.00\n"
                + "Sub Total                  Rs. 40,000.00\nGST                        Rs. 5,000.00\nGrand Total                Rs. 45,000.00\n";
        Resp good = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Test User", lines), SliceE2E.dischargeText("Test User"));
        ok("a bill whose lines add up raises no arithmetic finding", !has(good, "BILL_ARITHMETIC"), good.str("documentChecks"));

        String tamperedLines = lines.replace("Rs. 7,000.00", "Rs. 2,000.00");
        Resp t1 = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Test User", tamperedLines), SliceE2E.dischargeText("Test User"));
        ok("lines that do not add up to the sub total are flagged", has(t1, "BILL_ARITHMETIC") && t1.text().contains("35,000.00"), t1.str("documentChecks"));

        String inflatedTotal = lines.replace("Grand Total                Rs. 45,000.00", "Grand Total                Rs. 54,000.00");
        Resp t2 = submitDocs(reg(), "54000", bill("INV-DC-" + (++inv), "Test User", inflatedTotal), SliceE2E.dischargeText("Test User"));
        ok("a grand total that differs from the lines plus tax is flagged", has(t2, "BILL_ARITHMETIC") && t2.text().contains("54,000.00"), t2.str("documentChecks"));
        ok("a document warning means a person reads it (never auto-approved)", !"LOW".equals(t2.str("band")) && !"STP_APPROVED".equals(t2.str("status")), t2.str("band") + " " + t2.str("status"));

        String withDiscount = lines.replace("Sub Total", "Discount                   Rs. 1,000.00\nSub Total");
        Resp t3 = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Test User", withDiscount), SliceE2E.dischargeText("Test User"));
        ok("a bill with a discount line (layout not modelled) is left alone rather than guessed at", !has(t3, "BILL_ARITHMETIC"), t3.str("documentChecks"));

        Resp inflated = submitDocs(reg(), "38000", SliceE2E.sample("hospital-bill-inflated.pdf"), sampleDischarge);
        ok("the inflated sample bill (lines 40,000, sub total 33,000) is caught by arithmetic", has(inflated, "BILL_ARITHMETIC"), inflated.str("documentChecks"));

        byte[] edited = patchPdf(sampleBill, "ReportLab PDF Library - \\(opensource\\)", "Adobe Photoshop CC 2024 PDF Edit.\\(dummy\\)".substring(0, "ReportLab PDF Library - \\(opensource\\)".length()));
        Resp e1 = submitDocs(reg(), "45000", edited, sampleDischarge);
        ok("a PDF saved by an editing program is flagged", has(e1, "EDITED_WITH"), e1.str("documentChecks"));

        byte[] late = patchPdf(patchPdf(sampleBill, "/CreationDate (D:20000101", "/CreationDate (D:20261001"), "/ModDate (D:20000101", "/ModDate (D:20261120");
        Resp l1 = submitDocs(reg(), "45000", late, sampleDischarge);
        ok("a PDF changed weeks after it was made is flagged", has(l1, "MODIFIED_AFTER_CREATION"), l1.str("documentChecks"));
        ok("a PDF created before the bill date it shows is flagged", has(l1, "CREATED_BEFORE_BILL_DATE"), l1.str("documentChecks"));
        ok("placeholder 2000-01-01 file dates are ignored, not treated as evidence", !has(clean, "CREATED_BEFORE_BILL_DATE") && !has(clean, "MODIFIED_AFTER_CREATION"), clean.str("documentChecks"));

        byte[] png = encode(picture(300, 420), "png");
        byte[] aiPng = new byte[png.length + 40];
        System.arraycopy(png, 0, aiPng, 0, png.length);
        System.arraycopy("trainedAlgorithmicMedia".getBytes(), 0, aiPng, png.length, 23);
        Resp ai = submitDocs(reg(), "100", imgBill(), aiPng, sampleDischarge);
        ok("an image that declares itself AI-generated is flagged", has(ai, "AI_PROVENANCE"), ai.str("documentChecks"));
        byte[] sd = new byte[png.length + 40];
        System.arraycopy(png, 0, sd, 0, png.length);
        System.arraycopy("Steps: 20, Sampler: Euler".getBytes(), 0, sd, png.length, 25);
        sd[png.length + 25] = 0;
        Resp ai2 = submitDocs(reg(), "100", imgBill(), sd, sampleDischarge);
        ok("image-generator settings in a file are flagged", has(ai2, "AI_PROVENANCE"), ai2.str("documentChecks"));
        Resp plainImg = submitDocs(reg(), "100", imgBill(), encode(picture(300, 421), "png"), sampleDischarge);
        ok("an ordinary image with no such properties is not flagged for provenance", !has(plainImg, "AI_PROVENANCE"), plainImg.str("documentChecks"));

        BufferedImage base = picture(420, 600);
        Resp first = submitDocs(reg(), "100", imgBill(), encode(base, "png"), sampleDischarge);
        Resp resaved = submitDocs(reg(), "100", imgBill(), encode(scaled(base, 210, 300), "jpg"), sampleDischarge);
        ok("the same picture re-saved as a smaller JPEG on another claim is caught", has(resaved, "NEAR_DUPLICATE_IMAGE") && resaved.text().contains(first.str("number")), resaved.str("documentChecks"));
        Resp different = submitDocs(reg(), "100", imgBill(), encodeDifferent(), sampleDischarge);
        ok("a genuinely different picture is not called a duplicate", !has(different, "NEAR_DUPLICATE_IMAGE"), different.str("documentChecks"));

        String orig = lines;
        submitDocs(reg(), "45000", bill("INV-ORIG-" + (++inv), "Test User", orig), SliceE2E.dischargeText("Test User"));
        Resp renumbered = submitDocs(reg(), "45000", bill("INV-NEW-" + (++inv), "Test User", orig), SliceE2E.dischargeText("Test User"));
        ok("a bill copied with only the invoice number changed is caught, with the original claim named", has(renumbered, "NEAR_DUPLICATE_TEXT_NEW_INVOICE"), renumbered.str("documentChecks"));
        ok("and it is routed to a person", !"LOW".equals(renumbered.str("band")), renumbered.str("band"));

        Resp otherPatient = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Anil Kumar", lines), SliceE2E.dischargeText("Sunita Rao"));
        ok("a bill and discharge summary for two different people are flagged", has(otherPatient, "PATIENT_MISMATCH"), otherPatient.str("documentChecks"));
        Resp initials = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "R. Sharma", lines), SliceE2E.dischargeText("Rahul Sharma"));
        ok("'R. Sharma' and 'Rahul Sharma' are treated as the same person", !has(initials, "PATIENT_MISMATCH"), initials.str("documentChecks"));
        Resp other = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Meena Gupta", lines), SliceE2E.dischargeText("Meena Gupta"));
        ok("a patient who is not the member only gets an information note (family cover is normal)", has(other, "PATIENT_NOT_MEMBER") && !other.str("documentChecks").contains("WARNING"), other.str("documentChecks"));
        Resp sameTemplate = submitDocs(reg(), "20000", bill("INV-TPL-" + (++inv), "Priya Desai", lines.replace("45,000", "20,000")), SliceE2E.dischargeText("Priya Desai"));
        ok("a different patient on the same hospital template is NOT called a copy (hospitals reuse their layout)", !sameTemplate.text().contains("NEAR_DUPLICATE_TEXT"), sameTemplate.str("documentChecks"));

        String dis = "Sunrise Clinic\nDISCHARGE SUMMARY\nPatient Name: Test User\nDate of Admission: 10-10-2026\nDate of Discharge: 12-10-2026\n"
                + "Diagnosis at discharge: Acute appendicitis.\n";
        Resp hosp = submitDocs(reg(), "45000", bill("INV-DC-" + (++inv), "Test User", lines), dis.getBytes(StandardCharsets.UTF_8));
        ok("a bill and discharge summary from two different hospitals are flagged", has(hosp, "HOSPITAL_MISMATCH"), hosp.str("documentChecks"));

        String tok = reg();
        String cid = SliceE2E.newClaim(tok, "45000");
        SliceE2E.upload(tok, cid, "b.txt", "text/plain", bill("INV-DC-" + (++inv), "Test User", tamperedLines));
        SliceE2E.upload(tok, cid, "d.txt", "text/plain", SliceE2E.dischargeText("Test User"));
        SliceE2E.post("/api/claims/" + cid + "/submit", tok);
        Resp mine = SliceE2E.get("/api/claims/" + cid, tok);
        ok("the claimant never sees document checks, scores or findings", !mine.text().contains("documentChecks") && !mine.text().contains("BILL_ARITHMETIC")
                && !mine.text().toLowerCase().contains("fraud"), mine.text().length());

        long t0 = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            submitDocs(reg(), "45000", bill("INV-PF-" + (++inv), "Test User", lines.replace("8,000", (8000 + i) + "")), SliceE2E.dischargeText("Test User"));
        }
        double perClaim = (System.nanoTime() - t0) / 1e6 / 20;
        ok("document checks keep a full submit (7 requests) under 150 ms on average (" + String.format("%.0f", perClaim) + " ms)", perClaim < 150, perClaim);
    }

    static byte[] imgBill() {
        return bill("INV-IM-" + (++inv), "Test User", "Treatment charges      Rs. 100.00\nGrand Total            Rs. 100.00\n");
    }

    static byte[] encodeDifferent() throws Exception {
        BufferedImage img = new BufferedImage(420, 600, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 420, 600);
        for (int i = 0; i < 12; i++) {
            g.setColor(new Color(20 * i, 255 - 20 * i, 100));
            g.fillOval(10 + i * 25, 10 + (i * 47) % 500, 90, 60);
        }
        g.dispose();
        return encode(img, "png");
    }
}
