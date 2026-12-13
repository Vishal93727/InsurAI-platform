package claimflow.slice;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Reads the text out of simple text PDFs (the kind a billing system or a word processor writes). It handles the
 * ASCII85 and Flate filters and the text operators Tj, TJ, ' and ". It does not do OCR: a scanned PDF or a photo has
 * no text to read and yields an empty string, which the claim flow reports as "could not be read automatically".
 */
final class PdfText {

    private static final int MAX_STREAM_BYTES = 8 * 1024 * 1024;
    private static final int MAX_CHARS = 200_000;

    private PdfText() {
    }

    static String extract(byte[] pdf) {
        String raw = new String(pdf, StandardCharsets.ISO_8859_1);
        StringBuilder out = new StringBuilder();
        int pos = 0;
        while (out.length() < MAX_CHARS) {
            int s = raw.indexOf("stream", pos);
            if (s < 0) {
                break;
            }
            if (s >= 3 && raw.startsWith("end", s - 3)) {
                pos = s + 6;
                continue;
            }
            int dataStart = s + 6;
            if (raw.startsWith("\r\n", dataStart)) {
                dataStart += 2;
            } else if (raw.startsWith("\n", dataStart) || raw.startsWith("\r", dataStart)) {
                dataStart += 1;
            }
            int e = raw.indexOf("endstream", dataStart);
            if (e < 0) {
                break;
            }
            int dictStart = Math.max(raw.lastIndexOf("obj", s), 0);
            String dict = raw.substring(dictStart, s);
            byte[] body = new byte[e - dataStart];
            System.arraycopy(pdf, dataStart, body, 0, body.length);
            pos = e + 9;
            byte[] decoded = decode(dict, body);
            if (decoded == null) {
                continue;
            }
            String content = new String(decoded, StandardCharsets.ISO_8859_1);
            if (content.contains("BT")) {
                text(content, out);
            }
        }
        return tidy(out);
    }

    private static byte[] decode(String dict, byte[] body) {
        List<String> filters = new ArrayList<>();
        int f = dict.indexOf("/Filter");
        if (f >= 0) {
            String rest = dict.substring(f + 7);
            int end = rest.startsWith(" [") || rest.startsWith("[") ? rest.indexOf(']') : rest.indexOf('/', 2);
            String spec = end < 0 ? rest : rest.substring(0, Math.min(rest.length(), end + 1));
            for (String name : new String[] {"ASCII85Decode", "FlateDecode", "DCTDecode", "JPXDecode", "LZWDecode",
                    "RunLengthDecode", "ASCIIHexDecode", "CCITTFaxDecode"}) {
                int idx = spec.indexOf("/" + name);
                if (idx >= 0) {
                    filters.add(idx + ":" + name);
                }
            }
            filters.sort((a, b) -> Integer.compare(Integer.parseInt(a.split(":")[0]), Integer.parseInt(b.split(":")[0])));
        }
        byte[] data = body;
        try {
            for (String entry : filters) {
                String name = entry.substring(entry.indexOf(':') + 1);
                switch (name) {
                    case "ASCII85Decode" -> data = ascii85(data);
                    case "FlateDecode" -> data = inflate(data);
                    default -> {
                        return null; // an image or a filter we do not read
                    }
                }
            }
        } catch (RuntimeException | DataFormatException ex) {
            return null;
        }
        return data;
    }

    private static byte[] inflate(byte[] in) throws DataFormatException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(in);
            ByteArrayOutputStream out = new ByteArrayOutputStream(in.length * 4);
            byte[] buf = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    break;
                }
                out.write(buf, 0, n);
                if (out.size() > MAX_STREAM_BYTES) {
                    throw new DataFormatException("stream too large");
                }
            }
            return out.toByteArray();
        } finally {
            inflater.end();
        }
    }

    private static byte[] ascii85(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long group = 0;
        int count = 0;
        int i = 0;
        if (in.length >= 2 && in[0] == '<' && in[1] == '~') {
            i = 2;
        }
        for (; i < in.length; i++) {
            int c = in[i] & 0xFF;
            if (c == '~') {
                break;
            }
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0) {
                continue;
            }
            if (c == 'z' && count == 0) {
                out.write(0);
                out.write(0);
                out.write(0);
                out.write(0);
                continue;
            }
            if (c < '!' || c > 'u') {
                throw new IllegalArgumentException("bad ascii85");
            }
            group = group * 85 + (c - '!');
            count++;
            if (count == 5) {
                out.write((int) (group >> 24) & 0xFF);
                out.write((int) (group >> 16) & 0xFF);
                out.write((int) (group >> 8) & 0xFF);
                out.write((int) group & 0xFF);
                group = 0;
                count = 0;
            }
        }
        if (count > 1) {
            for (int k = count; k < 5; k++) {
                group = group * 85 + 84;
            }
            for (int k = 0; k < count - 1; k++) {
                out.write((int) (group >> (24 - 8 * k)) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    /** Walks a content stream and appends the text shown by the text operators. */
    private static void text(String c, StringBuilder out) {
        List<String> pending = new ArrayList<>(); // string operands since the last operator
        int i = 0;
        int n = c.length();
        while (i < n && out.length() < MAX_CHARS) {
            char ch = c.charAt(i);
            if (ch == '(') {
                int[] end = new int[1];
                pending.add(literal(c, i, end));
                i = end[0];
            } else if (ch == '<' && i + 1 < n && c.charAt(i + 1) != '<') {
                int close = c.indexOf('>', i);
                if (close < 0) {
                    break;
                }
                pending.add(hex(c.substring(i + 1, close)));
                i = close + 1;
            } else if (ch == '[' || ch == ']' || Character.isWhitespace(ch)) {
                i++;
            } else if (ch == '%') {
                while (i < n && c.charAt(i) != '\n' && c.charAt(i) != '\r') {
                    i++;
                }
            } else {
                int j = i;
                while (j < n && !Character.isWhitespace(c.charAt(j)) && "()[]<>/%".indexOf(c.charAt(j)) < 0) {
                    j++;
                }
                if (j == i) { // a name like /F1 or a stray delimiter
                    j = i + 1;
                    while (j < n && !Character.isWhitespace(c.charAt(j)) && "()[]<>/%".indexOf(c.charAt(j)) < 0) {
                        j++;
                    }
                    i = j;
                    continue;
                }
                String op = c.substring(i, j);
                i = j;
                switch (op) {
                    case "Tj", "TJ" -> {
                        for (String s : pending) {
                            out.append(s);
                        }
                        pending.clear();
                    }
                    case "'", "\"" -> {
                        newline(out);
                        for (String s : pending) {
                            out.append(s);
                        }
                        pending.clear();
                    }
                    case "Td", "TD", "T*", "Tm", "ET", "BT" -> {
                        newline(out);
                        pending.clear();
                    }
                    default -> {
                        if (!op.isEmpty() && !Character.isDigit(op.charAt(0)) && op.charAt(0) != '-'
                                && op.charAt(0) != '.' && op.charAt(0) != '+') {
                            pending.clear();
                        }
                    }
                }
            }
        }
    }

    private static void newline(StringBuilder out) {
        if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
            out.append('\n');
        }
    }

    private static String literal(String c, int start, int[] endOut) {
        StringBuilder b = new StringBuilder();
        int depth = 0;
        int i = start;
        int n = c.length();
        while (i < n) {
            char ch = c.charAt(i);
            if (ch == '\\' && i + 1 < n) {
                char nx = c.charAt(i + 1);
                switch (nx) {
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case '(', ')', '\\' -> b.append(nx);
                    case '\n' -> { /* line continuation */ }
                    case '\r' -> {
                        if (i + 2 < n && c.charAt(i + 2) == '\n') {
                            i++;
                        }
                    }
                    default -> {
                        if (nx >= '0' && nx <= '7') {
                            int v = 0;
                            int k = 0;
                            while (k < 3 && i + 1 + k < n && c.charAt(i + 1 + k) >= '0' && c.charAt(i + 1 + k) <= '7') {
                                v = v * 8 + (c.charAt(i + 1 + k) - '0');
                                k++;
                            }
                            b.append((char) (v & 0xFF));
                            i += k - 1;
                        } else {
                            b.append(nx);
                        }
                    }
                }
                i += 2;
                continue;
            }
            if (ch == '(') {
                depth++;
                if (depth > 1) {
                    b.append(ch);
                }
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    endOut[0] = i + 1;
                    return b.toString();
                }
                b.append(ch);
            } else {
                b.append(ch);
            }
            i++;
        }
        endOut[0] = n;
        return b.toString();
    }

    private static String hex(String h) {
        String clean = h.replaceAll("\\s+", "");
        if (clean.length() % 2 == 1) {
            clean += "0";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < clean.length(); i += 2) {
            try {
                b.append((char) Integer.parseInt(clean.substring(i, i + 2), 16));
            } catch (NumberFormatException e) {
                return "";
            }
        }
        return b.toString();
    }

    private static String tidy(StringBuilder raw) {
        String s = raw.toString().replace("\r", "");
        s = s.replaceAll("[^\\n\\t\\x20-\\x7E\\u00A0-\\u00FF]", " ");
        s = s.replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n");
        return s.strip();
    }
}
