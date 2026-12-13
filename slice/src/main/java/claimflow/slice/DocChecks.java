package claimflow.slice;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Checks on the documents themselves, as opposed to the fields read from them. Everything here is deterministic code, never a
 * model, and every result is a finding for a person to weigh, never a verdict. Findings are for staff only: the claimant is
 * never shown them.
 *
 * Honest limits: file properties can be removed or forged, so a file with none proves nothing, and a finding only says "look here".
 * Image similarity here catches the same picture saved again or resized, not a freshly photographed or re-created bill.
 */
final class DocChecks {

    private DocChecks() {
    }

    enum Sev { INFO, WARNING }

    record Finding(String code, Sev severity, String message) {
    }

    /** What one document looks like, for comparing with other claims. */
    record Fingerprint(String claimNumber, String fileName, long imageHash, boolean hasImageHash, Set<String> shingles, String invoice, String patient, Long total) {
    }

    // ------------------------------------------------------------------------------------------------ bill arithmetic

    private static final Pattern MONEY_LINE = Pattern.compile(
            "(?m)^\\s*([A-Za-z][A-Za-z0-9 ()/&.,'-]{1,70}?)\\s*[:\\-]?\\s*(?:rs\\.?|inr|₹)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*$",
            Pattern.CASE_INSENSITIVE);

    /** Do the lines of a bill add up to its own sub total and grand total? Skips bills that use discounts or advances. */
    static List<Finding> arithmetic(String billText) {
        List<Finding> out = new ArrayList<>();
        if (billText == null) {
            return out;
        }
        // PdfText may put label and amount on separate lines; join "label\n\namount" pairs first.
        String joined = billText.replaceAll("(?m)([A-Za-z)])\\s*\\n\\s*\\n?\\s*((?:rs\\.?|inr|₹)\\s*[0-9])", "$1 $2");
        BigDecimal items = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal sub = null;
        BigDecimal grand = null;
        int itemCount = 0;
        Matcher m = MONEY_LINE.matcher(joined);
        while (m.find()) {
            String label = m.group(1).toLowerCase(Locale.ROOT).strip();
            BigDecimal v = new BigDecimal(m.group(2).replace(",", ""));
            if (label.contains("discount") || label.contains("advance") || label.contains("deposit") || label.contains("balance")
                    || label.contains("paid") || label.contains("insurance") || label.contains("tpa") || label.contains("round")) {
                return out; // a layout this simple check does not model: say nothing rather than guess
            }
            if (label.contains("grand total") || label.contains("total payable") || label.contains("net payable")
                    || label.contains("amount payable") || label.contains("net amount") || label.equals("total")) {
                grand = v;
            } else if (label.contains("sub total") || label.contains("subtotal")) {
                sub = v;
            } else if (label.contains("gst") || label.contains("tax") || label.contains("cgst") || label.contains("sgst")) {
                tax = tax.add(v);
            } else {
                items = items.add(v);
                itemCount++;
            }
        }
        if (grand == null) {
            return out;
        }
        if (sub != null && itemCount > 0 && items.subtract(sub).abs().compareTo(BigDecimal.ONE) > 0) {
            out.add(new Finding("BILL_ARITHMETIC", Sev.WARNING, "The charges on the bill add up to " + money(items) + " but the bill's own sub total says "
                    + money(sub) + ". Either a line was changed or the bill was edited."));
        }
        BigDecimal base = sub != null ? sub : (itemCount > 0 ? items : null);
        if (base != null && base.add(tax).subtract(grand).abs().compareTo(BigDecimal.ONE) > 0) {
            out.add(new Finding("BILL_ARITHMETIC", Sev.WARNING, "The bill's own lines and tax add up to " + money(base.add(tax))
                    + " but its grand total says " + money(grand) + "."));
        }
        return out;
    }

    private static String money(BigDecimal v) {
        return "Rs. " + String.format(Locale.ROOT, "%,.2f", v);
    }

    // ------------------------------------------------------------------------------------------------ names

    private static Set<String> nameTokens(String n) {
        Set<String> out = new HashSet<>();
        if (n == null) {
            return out;
        }
        for (String t : n.toLowerCase(Locale.ROOT).replaceAll("\\b(mr|mrs|ms|miss|shri|smt|dr|baby|master)\\b\\.?", " ")
                .replaceAll("[^a-z ]", " ").split("\\s+")) {
            if (t.length() > 1) {
                out.add(t);
            }
        }
        return out;
    }

    /** True when two names share at least one whole word, so "R. Sharma" and "Rahul Sharma" count as the same person. */
    static boolean sameWho(String a, String b) {
        Set<String> x = nameTokens(a);
        Set<String> y = nameTokens(b);
        if (x.isEmpty() || y.isEmpty()) {
            return true; // nothing to compare
        }
        for (String t : x) {
            if (y.contains(t)) {
                return true;
            }
        }
        return false;
    }

    static boolean sameHospital(String a, String b) {
        Set<String> x = hospitalTokens(a);
        Set<String> y = hospitalTokens(b);
        if (x.isEmpty() || y.isEmpty()) {
            return true;
        }
        for (String t : x) {
            if (y.contains(t)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> hospitalTokens(String n) {
        Set<String> out = nameTokens(n);
        out.removeAll(Set.of("hospital", "hospitals", "clinic", "medical", "centre", "center", "institute", "nursing", "home", "the", "and", "of", "care", "health", "healthcare"));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ file properties

    private static final Pattern PDF_INFO = Pattern.compile("/(Producer|Creator|CreationDate|ModDate)\\s*\\(([^)]{0,200})\\)");
    private static final String[] EDITORS = {"photoshop", "illustrator", "canva", "gimp", "pixlr", "sejda", "ilovepdf", "smallpdf", "pdfescape",
            "pdffiller", "online2pdf", "pdf24", "foxit phantom", "nitro", "inkscape", "libreoffice draw", "paint", "picsart", "snapseed"};
    private static final String[] AI_MARKERS = {"trainedalgorithmicmedia", "compositesynthetic", "algorithmicmedia", "midjourney", "dall-e", "dall·e",
            "stable diffusion", "stablediffusion", "firefly", "openai", "generative fill", "sdxl"};

    /** Properties a PDF carries about how it was made. Only the plain (uncompressed) document-information entries are read. */
    static List<Finding> fileProperties(byte[] bytes, String contentType, LocalDate billDate) {
        List<Finding> out = new ArrayList<>();
        if (bytes == null || bytes.length == 0) {
            return out;
        }
        String latin = new String(bytes, 0, Math.min(bytes.length, 2_000_000), StandardCharsets.ISO_8859_1);
        String lower = latin.toLowerCase(Locale.ROOT);
        for (String marker : AI_MARKERS) {
            if (lower.contains(marker)) {
                out.add(new Finding("AI_PROVENANCE", Sev.WARNING, "The file itself says it was made or changed by an AI image tool (\"" + marker
                        + "\"). Ask the claimant for the original bill from the hospital."));
                break;
            }
        }
        if (lower.contains("steps:") && lower.contains("sampler:")) {
            out.add(new Finding("AI_PROVENANCE", Sev.WARNING, "The file carries image-generator settings (steps and sampler), which are written by AI image tools."));
        }
        if (lower.contains("c2pa") || lower.contains("contentcredentials")) {
            out.add(new Finding("PROVENANCE_PRESENT", Sev.INFO, "The file carries content credentials (C2PA). They were not verified here; a person can check who signed them."));
        }
        if (!latin.startsWith("%PDF")) {
            // image: look for an editing tool written into the picture's own properties
            for (String ed : EDITORS) {
                if (lower.contains(ed)) {
                    out.add(new Finding("EDITED_WITH", Sev.INFO, "The image's properties name an editing program (\"" + ed + "\"). Many honest files do; look at the amounts."));
                    break;
                }
            }
            return out;
        }
        String producer = null;
        String creator = null;
        String created = null;
        String modified = null;
        Matcher m = PDF_INFO.matcher(latin);
        while (m.find()) {
            switch (m.group(1)) {
                case "Producer" -> producer = m.group(2);
                case "Creator" -> creator = m.group(2);
                case "CreationDate" -> created = m.group(2);
                default -> modified = m.group(2);
            }
        }
        String tool = ((producer == null ? "" : producer) + " " + (creator == null ? "" : creator)).toLowerCase(Locale.ROOT);
        for (String ed : EDITORS) {
            if (tool.contains(ed)) {
                out.add(new Finding("EDITED_WITH", Sev.WARNING, "The PDF says it was made or last saved with an image or PDF editing program (\"" + ed
                        + "\"). A hospital's billing system does not normally produce this. Ask for the original."));
                break;
            }
        }
        LocalDate c = pdfDate(created);
        LocalDate mod = pdfDate(modified);
        if (c != null && mod != null && mod.isAfter(c.plusDays(1))) {
            out.add(new Finding("MODIFIED_AFTER_CREATION", Sev.WARNING, "The PDF was changed " + java.time.temporal.ChronoUnit.DAYS.between(c, mod)
                    + " days after it was created (" + c + " then " + mod + "). A bill is not normally edited after it is issued."));
        }
        if (c != null && billDate != null && c.isBefore(billDate.minusDays(1))) {
            out.add(new Finding("CREATED_BEFORE_BILL_DATE", Sev.WARNING, "The file was created on " + c + ", before the bill date it shows (" + billDate + ")."));
        }
        return out;
    }

    private static LocalDate pdfDate(String raw) {
        if (raw == null) {
            return null;
        }
        Matcher m = Pattern.compile("D:(\\d{4})(\\d{2})(\\d{2})").matcher(raw);
        if (!m.find()) {
            return null;
        }
        try {
            if (Integer.parseInt(m.group(1)) < 2001) {
                return null; // 1970, 1980 and 2000-01-01 are "no date set" placeholders written by tools, not real dates
            }
            return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------------ similarity

    /** A 64-bit difference hash of a picture: unchanged by resizing, re-saving as another format, or mild compression. */
    static Long imageHash(byte[] bytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null || img.getWidth() < 16 || img.getHeight() < 16) {
                return null;
            }
            int w = 9;
            int h = 8;
            double[][] g = new double[h][w];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int x0 = x * img.getWidth() / w;
                    int x1 = Math.max(x0 + 1, (x + 1) * img.getWidth() / w);
                    int y0 = y * img.getHeight() / h;
                    int y1 = Math.max(y0 + 1, (y + 1) * img.getHeight() / h);
                    double sum = 0;
                    int n = 0;
                    for (int yy = y0; yy < y1; yy += Math.max(1, (y1 - y0) / 8)) {
                        for (int xx = x0; xx < x1; xx += Math.max(1, (x1 - x0) / 8)) {
                            int p = img.getRGB(xx, yy);
                            sum += 0.299 * ((p >> 16) & 255) + 0.587 * ((p >> 8) & 255) + 0.114 * (p & 255);
                            n++;
                        }
                    }
                    g[y][x] = sum / n;
                }
            }
            long bits = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w - 1; x++) {
                    bits = (bits << 1) | (g[y][x] > g[y][x + 1] ? 1 : 0);
                }
            }
            return bits;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    static Set<String> shingles(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) {
            return out;
        }
        String[] w = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9. ]", " ").split("\\s+");
        for (int i = 0; i + 2 < w.length; i++) {
            out.add(w[i] + " " + w[i + 1] + " " + w[i + 2]);
        }
        return out;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int inter = 0;
        for (String s : a) {
            if (b.contains(s)) {
                inter++;
            }
        }
        return inter / (double) (a.size() + b.size() - inter);
    }

    /** Is this document, or its picture, essentially one already filed on another claim? */
    static List<Finding> similarTo(Fingerprint mine, List<Fingerprint> others) {
        List<Finding> out = new ArrayList<>();
        for (Fingerprint o : others) {
            if (mine.hasImageHash() && o.hasImageHash() && Long.bitCount(mine.imageHash() ^ o.imageHash()) <= 6) {
                out.add(new Finding("NEAR_DUPLICATE_IMAGE", Sev.WARNING, "The picture in " + mine.fileName() + " looks the same as a picture filed on claim "
                        + o.claimNumber() + " (" + o.fileName() + "), even though the file is not byte-for-byte identical. It may have been saved again or resized."));
                continue;
            }
            boolean sameSubject = mine.patient() != null && mine.total() != null && sameWho(mine.patient(), o.patient()) && mine.total().equals(o.total());
            // Hospitals reuse one template for every patient, so similar wording alone proves nothing: it must also be the same patient and the same total.
            if (sameSubject && mine.shingles().size() >= 12 && jaccard(mine.shingles(), o.shingles()) >= 0.8) {
                boolean sameInvoice = mine.invoice() != null && mine.invoice().equalsIgnoreCase(o.invoice());
                out.add(new Finding(sameInvoice ? "NEAR_DUPLICATE_TEXT" : "NEAR_DUPLICATE_TEXT_NEW_INVOICE", Sev.WARNING,
                        sameInvoice ? "The text of " + mine.fileName() + " is almost the same as a document on claim " + o.claimNumber() + "."
                                : "The text of " + mine.fileName() + " is almost identical to a bill on claim " + o.claimNumber()
                                + " but with a different invoice number. Someone may have changed the number to get past the duplicate check."));
            }
        }
        return out;
    }
}
