package com.insurai.platform.core.document.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * What a file really is, judged by its first bytes rather than by the name or MIME type the client sent. A browser
 * will happily label anything as {@code application/pdf}; a claim document that is actually an executable, or a
 * page of HTML, must not be accepted because of what its upload said about itself.
 */
public enum FileSignature {
    PDF("application/pdf"), PNG("image/png"), JPEG("image/jpeg");

    private final String contentType;

    FileSignature(String contentType) {
        this.contentType = contentType;
    }

    public String contentType() {
        return contentType;
    }

    /** The file type indicated by the leading bytes, if it is one we accept. */
    public static Optional<FileSignature> detect(byte[] head) {
        if (head == null || head.length < 4) {
            return Optional.empty();
        }
        if (head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F') {
            return Optional.of(PDF);
        }
        if ((head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G') {
            return Optional.of(PNG);
        }
        if ((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) {
            return Optional.of(JPEG);
        }
        return Optional.empty();
    }

    /** The signature a declared MIME type promises. */
    public static Optional<FileSignature> forContentType(String declared) {
        if (declared == null) {
            return Optional.empty();
        }
        switch (declared.strip().toLowerCase(Locale.ROOT)) {
            case "application/pdf":
                return Optional.of(PDF);
            case "image/png":
                return Optional.of(PNG);
            case "image/jpeg":
            case "image/jpg":
                return Optional.of(JPEG);
            default:
                return Optional.empty();
        }
    }

    public enum Verdict { OK, UNSUPPORTED, MISMATCH }

    public record Check(Verdict verdict, FileSignature detected, String message) {
        public boolean ok() {
            return verdict == Verdict.OK;
        }
    }

    /** Does the content match what the upload claimed? */
    public static Check check(String declaredContentType, byte[] head) {
        Optional<FileSignature> actual = detect(head);
        Optional<FileSignature> promised = forContentType(declaredContentType);
        if (actual.isEmpty()) {
            return new Check(Verdict.UNSUPPORTED, null,
                    "the file is not a PDF, PNG or JPEG, whatever its name or type says");
        }
        if (promised.isPresent() && promised.get() != actual.get()) {
            return new Check(Verdict.MISMATCH, actual.get(),
                    "the file was declared as " + declaredContentType + " but its content is " + actual.get().contentType());
        }
        return new Check(Verdict.OK, actual.get(), "ok");
    }
}
