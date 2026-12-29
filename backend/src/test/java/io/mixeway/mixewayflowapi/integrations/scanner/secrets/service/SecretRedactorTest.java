package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class SecretRedactorTest {

    private static final String HEADER = "-----BEGIN RSA " + "PRIVATE KEY-----";
    private static final String FOOTER = "-----END RSA " + "PRIVATE KEY-----";
    private static final String BODY_1 = "MIIEowIBAAKC" + "AQEA";
    private static final String BODY_2 = "q7Lp2vX9" + "sT4kWm1Z";

    @Test
    void pemBlockIsMaskedInNumberedFileOutput() {
        String text = "  10: " + HEADER + "\n  11: " + BODY_1 + "\n  12: " + BODY_2 + "\n  13: " + FOOTER + "\n";

        String out = new SecretRedactor(HEADER, List.of(), false).redact(text);

        assertFalse(out.contains(BODY_1));
        assertFalse(out.contains(BODY_2));
        assertTrue(out.contains(SecretRedactor.SECRET));
        assertTrue(out.contains("-----END RSA"));
    }

    @Test
    void pemBlockKeepsItsHeadersAndIsLabelledByItsOwner() {
        String text = "10| " + HEADER + "\n11| " + BODY_1 + "\n12| " + FOOTER + "\n";
        String expected = "10| " + HEADER + "\n%s\n12| " + FOOTER + "\n";

        assertEquals(expected.formatted(SecretRedactor.OTHER_SECRET),
                new SecretRedactor("unrelated-value", List.of(), false).redact(text));
        assertEquals(expected.formatted(SecretRedactor.SECRET),
                new SecretRedactor(HEADER + "\n" + BODY_1 + "\n" + FOOTER, List.of(), false).redact(text));
    }

    @Test
    void wholeMultiLineValueKeepsThePemHeaders() {
        String key = HEADER + "\n" + BODY_1 + "\n" + FOOTER;

        String out = new SecretRedactor(key, List.of(), false).redact(key);

        assertEquals(HEADER + "\n" + SecretRedactor.SECRET + "\n" + FOOTER, out);
    }

    @Test
    void revealQuotesRegexMetacharacters() {
        String pattern = new SecretRedactor("a+b(c)$", List.of(), false).reveal(SecretRedactor.SECRET);

        assertTrue(Pattern.compile(pattern).matcher("x a+b(c)$ y").find());
        assertFalse(Pattern.compile(pattern).matcher("aab(c)").find());
    }

    @Test
    void revealOnlySubstitutesTheGroupMarker() {
        SecretRedactor redactor = new SecretRedactor("K1", List.of("K2"), false);
        String broken = "([" + SecretRedactor.OTHER_SECRET;

        assertEquals(broken, redactor.reveal(broken));
        assertEquals("([" + Pattern.quote("K1"), redactor.reveal("([" + SecretRedactor.SECRET));
        assertEquals(SecretRedactor.SECRET,
                new SecretRedactor(null, List.of(), false).reveal(SecretRedactor.SECRET));
        assertEquals(SecretRedactor.SECRET,
                new SecretRedactor("  ", List.of(), false).reveal(SecretRedactor.SECRET));
    }

    @Test
    void groupValueIsMasked() {
        assertEquals("key=" + SecretRedactor.SECRET + " x",
                new SecretRedactor("K1", List.of(), false).redact("key=K1 x"));
    }

    @Test
    void otherCandidatesAreMasked() {
        assertEquals("a=" + SecretRedactor.OTHER_SECRET + " b=" + SecretRedactor.SECRET,
                new SecretRedactor("K1", List.of("Z9"), false).redact("a=Z9 b=K1"));
    }

    @Test
    void longerValueIsMaskedBeforeItsPrefix() {
        assertEquals("v=" + SecretRedactor.SECRET,
                new SecretRedactor("abc123def456", List.of("abc123"), false).redact("v=abc123def456"));
    }

    @Test
    void shorterGroupValueDoesNotExposeTheRestOfALongerOne() {
        assertEquals("v=" + SecretRedactor.OTHER_SECRET + " w=" + SecretRedactor.SECRET,
                new SecretRedactor("abc123", List.of("abc123def456"), false).redact("v=abc123def456 w=abc123"));
    }

    @Test
    void overlappingValuesLeaveNoRemainder() {
        assertEquals(SecretRedactor.SECRET + SecretRedactor.OTHER_SECRET,
                new SecretRedactor("abcdef", List.of("defghi"), false).redact("abcdefghi"));
    }

    @Test
    void markersAreNotRewrittenByLaterValues() {
        assertEquals(SecretRedactor.OTHER_SECRET + " " + SecretRedactor.SECRET,
                new SecretRedactor("SECRET", List.of("longer-value"), false).redact("longer-value SECRET"));
    }

    @Test
    void blankValuesAreIgnored() {
        assertEquals("some text",
                new SecretRedactor(null, Arrays.asList("", " ", null), false).redact("some text"));
    }

    @Test
    void rawModeLeavesTextAlone() {
        String text = "key=K1 " + HEADER + "\n" + BODY_1 + "\n" + FOOTER;

        assertEquals(text, new SecretRedactor("K1", List.of(), true).redact(text));
    }

    @Test
    void pemBlockCutOffByTheExcerptIsMasked() {
        SecretRedactor redactor = new SecretRedactor("unrelated-value", List.of(), false);

        String head = redactor.redact("  10: " + HEADER + "\n  11: " + BODY_1 + "\n  12: " + BODY_2 + "\n");
        assertFalse(head.contains(BODY_1));
        assertFalse(head.contains(BODY_2));
        assertTrue(head.contains(HEADER));
        assertTrue(head.contains(SecretRedactor.OTHER_SECRET));

        String tail = redactor.redact("  10: int port = 5432;\n  11: " + BODY_1 + "\n  12: " + BODY_2
                + "\n  13: " + FOOTER + "\n");
        assertFalse(tail.contains(BODY_1));
        assertFalse(tail.contains(BODY_2));
        assertTrue(tail.contains("int port = 5432;"));
        assertTrue(tail.contains(FOOTER));
        assertTrue(tail.contains(SecretRedactor.OTHER_SECRET));
    }

    @Test
    void cutOffEncryptedAndArmoredKeysAreMasked() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        String encrypted = redactor.redact("1| " + HEADER + "\n2| Proc-Type: 4,ENCRYPTED\n3| DEK-Info: AES,AB12\n4| \n5| "
                + BODY_1 + "\n6| next = 1;\n");
        assertFalse(encrypted.contains(BODY_1));
        assertTrue(encrypted.contains("next = 1;"));

        String armored = redactor.redact("7| " + BODY_1 + "\n8| =njUN\n9| -----END PGP " + "PRIVATE KEY BLOCK-----\n");
        assertFalse(armored.contains(BODY_1));
    }

    @Test
    void cutOffKeyInConcatenatedStringsIsMasked() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        String trailingPlus = redactor.redact("\"" + HEADER + "\\n\" +\n\"" + BODY_1 + "\\n\" +\n\"" + BODY_2 + "\\n\" +\n");
        assertFalse(trailingPlus.contains(BODY_1));
        assertFalse(trailingPlus.contains(BODY_2));

        String leadingPlus = redactor.redact("key = \"" + HEADER + "\\n\"\n    + \"" + BODY_1 + "\\n\"\n    + \"" + BODY_2 + "\"\n");
        assertFalse(leadingPlus.contains(BODY_1));
        assertFalse(leadingPlus.contains(BODY_2));
    }

    @Test
    void pemBlockOnOneLineIsMasked() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        String whole = redactor.redact("{\"key\": \"" + HEADER + "\\n" + BODY_1 + "\\n" + BODY_2 + "\\n" + FOOTER + "\\n\"}");
        assertEquals("{\"key\": \"" + HEADER + SecretRedactor.OTHER_SECRET + FOOTER + "\\n\"}", whole);

        String clipped = redactor.redact("3| key: \"" + HEADER + "\\n" + BODY_1 + "\\n" + BODY_2 + " …(truncated)\n");
        assertFalse(clipped.contains(BODY_1));
        assertFalse(clipped.contains(BODY_2));

        String endOnly = redactor.redact("  key: \"" + BODY_1 + "\\n" + BODY_2 + "\\n" + FOOTER + "\"");
        assertFalse(endOnly.contains(BODY_2));
    }

    @Test
    void linesOfAMultiLineValueAreMaskedOnTheirOwn() {
        String key = String.join("\n", HEADER, BODY_1, BODY_2, FOOTER);
        String text = "  20: int a = 1;\n  21: " + BODY_2 + "\n  22: int b = 2;\n";

        String out = new SecretRedactor(key, List.of(), false).redact(text);

        assertEquals("  20: int a = 1;\n  21: " + SecretRedactor.SECRET + "\n  22: int b = 2;\n", out);
    }

    @Test
    void toStringHidesTheValues() {
        String out = new SecretRedactor("group-value-1", List.of("other-value-2"), false).toString();

        assertFalse(out.contains("group-value-1"));
        assertFalse(out.contains("other-value-2"));
    }

    @Test
    void longLineDoesNotStallRedaction() {
        String unfinished = "-----BEGIN ".repeat(200_000 / 11);
        String manyHeaders = "-----BEGIN X-----".repeat(200_000 / 17);
        SecretRedactor redactor = new SecretRedactor("group-value-1", List.of(), false);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            redactor.redact(unfinished);
            redactor.redact(manyHeaders);
        });
    }
}
