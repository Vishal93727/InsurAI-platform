package com.insurai.platform.core.document.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DocumentDomainTest {

    private static final byte[] PDF = "%PDF-1.4 rest of file".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10};
    private static final byte[] EXE = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0};
    private static final byte[] HTML = "<html><script>alert(1)</script>".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("the SHA-256 fingerprint matches the published test vectors")
    void sha256Vectors() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Sha256.hex("abc".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(new byte[0]));
    }

    @Test
    @DisplayName("identical bytes give identical fingerprints and any change gives a different one")
    void sha256Behaviour() {
        assertEquals(Sha256.hex(PDF), Sha256.hex(PDF.clone()));
        byte[] changed = PDF.clone();
        changed[changed.length - 1] ^= 1;
        assertFalse(Sha256.hex(PDF).equals(Sha256.hex(changed)));
        assertEquals(64, Sha256.hex(PDF).length());
    }

    @Test
    @DisplayName("PDF, PNG and JPEG are recognised by their leading bytes")
    void detects() {
        assertEquals(Optional.of(FileSignature.PDF), FileSignature.detect(PDF));
        assertEquals(Optional.of(FileSignature.PNG), FileSignature.detect(PNG));
        assertEquals(Optional.of(FileSignature.JPEG), FileSignature.detect(JPG));
        assertTrue(FileSignature.detect(EXE).isEmpty());
        assertTrue(FileSignature.detect(HTML).isEmpty());
        assertTrue(FileSignature.detect(new byte[2]).isEmpty());
        assertTrue(FileSignature.detect(null).isEmpty());
    }

    @Test
    @DisplayName("a file whose content matches its declared type is accepted")
    void matchingTypeIsAccepted() {
        assertTrue(FileSignature.check("application/pdf", PDF).ok());
        assertTrue(FileSignature.check("image/jpg", JPG).ok());
        assertTrue(FileSignature.check("IMAGE/PNG ", PNG).ok());
    }

    @Test
    @DisplayName("an executable or HTML page labelled as a PDF is refused")
    void disguisedFilesAreRefused() {
        var exe = FileSignature.check("application/pdf", EXE);
        assertEquals(FileSignature.Verdict.UNSUPPORTED, exe.verdict());
        assertEquals(FileSignature.Verdict.UNSUPPORTED, FileSignature.check("application/pdf", HTML).verdict());
    }

    @Test
    @DisplayName("a real image sent as a PDF is a mismatch, and says what it actually is")
    void mismatchIsExplained() {
        var c = FileSignature.check("application/pdf", PNG);
        assertEquals(FileSignature.Verdict.MISMATCH, c.verdict());
        assertEquals(FileSignature.PNG, c.detected());
        assertTrue(c.message().contains("image/png"));
    }
}
