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

    private static final String PGP_HEADER = "-----BEGIN PGP " + "PRIVATE KEY BLOCK-----";
    private static final String PGP_FOOTER = "-----END PGP " + "PRIVATE KEY BLOCK-----";
    private static final String LONG_1 = BODY_1 + BODY_2 + "Hd83kQpL".repeat(5);
    private static final String LONG_2 = BODY_2 + BODY_1 + "n5Tb2WcY".repeat(5);
    private static final String CLIPPED = " …(truncated)";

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
        String expected = "10| " + HEADER + "%s" + FOOTER + "\n";

        assertEquals(expected.formatted(SecretRedactor.OTHER_SECRET),
                new SecretRedactor("unrelated-value", List.of(), false).redact(text));
        assertEquals(expected.formatted(SecretRedactor.SECRET),
                new SecretRedactor(HEADER + "\n" + BODY_1 + "\n" + FOOTER, List.of(), false).redact(text));
    }

    @Test
    void wholeMultiLineValueKeepsThePemHeaders() {
        String key = HEADER + "\n" + BODY_1 + "\n" + FOOTER;

        String out = new SecretRedactor(key, List.of(), false).redact(key);

        assertEquals(HEADER + SecretRedactor.SECRET + FOOTER, out);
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
        // Known limit: with no BEGIN header anywhere, the piece sharing its line with `key: "` is not
        // recognised as key material. Clipping cannot produce this, as it keeps the start of a line.
        assertTrue(endOnly.contains(BODY_1));
    }

    @Test
    void linesOfAMultiLineValueAreMaskedOnTheirOwn() {
        String key = String.join("\n", HEADER, BODY_1, BODY_2, FOOTER);
        String text = "  20: int a = 1;\n  21: " + BODY_2 + "\n  22: int b = 2;\n";

        String out = new SecretRedactor(key, List.of(), false).redact(text);

        assertEquals("  20: int a = 1;\n  21: " + SecretRedactor.SECRET + "\n  22: int b = 2;\n", out);
    }

    @Test
    void valueCutByLineClippingIsMasked() {
        String value = "Zx9Qk7Lp2mNv4RtY".repeat(50);
        String visible = value.substring(0, 60);
        SecretRedactor redactor = new SecretRedactor(value, List.of(), false);

        for (String prefix : List.of("3| key=", "src/app.json:3: key=")) {
            String out = redactor.redact(prefix + visible + CLIPPED + "\n");

            assertEquals(prefix + SecretRedactor.SECRET + CLIPPED + "\n", out);
        }
    }

    @Test
    void partOfAKeyLineCutByClippingIsMasked() {
        String key = String.join("\n", HEADER, LONG_1, LONG_2, FOOTER);
        String text = "3| \"" + HEADER + "\\n" + LONG_1 + "\\n" + LONG_2.substring(0, 30) + CLIPPED + "\n";

        String out = new SecretRedactor(key, List.of(), false).redact(text);

        assertFalse(out.contains(LONG_1));
        assertFalse(out.contains(LONG_2.substring(0, 30)));
        assertTrue(out.contains(SecretRedactor.SECRET));
    }

    @Test
    void pgpArmorHeadersBelongToTheKey() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);
        String armor = "Version: GnuPG v2\nComment: x\n\n" + BODY_1 + "\n" + BODY_2 + "\n";

        String head = redactor.redact(PGP_HEADER + "\n" + armor + "int x = 1;\n");
        assertFalse(head.contains(BODY_1));
        assertFalse(head.contains(BODY_2));
        assertTrue(head.contains("int x = 1;"));

        String tail = redactor.redact("int x = 1;\n" + armor + PGP_FOOTER + "\n");
        assertFalse(tail.contains(BODY_1));
        assertFalse(tail.contains(BODY_2));
        assertTrue(tail.contains("int x = 1;"));
    }

    @Test
    void commentedOutKeyIsMasked() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        for (String comment : List.of("# ", "// ")) {
            String body = comment + BODY_1 + "\n" + comment + BODY_2 + "\n";

            String head = redactor.redact(comment + HEADER + "\n" + body);
            assertFalse(head.contains(BODY_1), comment);
            assertFalse(head.contains(BODY_2), comment);

            String tail = redactor.redact(body + comment + FOOTER + "\n");
            assertFalse(tail.contains(BODY_1), comment);
            assertFalse(tail.contains(BODY_2), comment);
        }
    }

    @Test
    void keyOnOneLineWithSpacesIsMaskedWhenClipped() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        String head = redactor.redact("3| KEY=\"" + HEADER + " " + LONG_1 + " " + LONG_2.substring(0, 30) + CLIPPED + "\n");
        assertFalse(head.contains(LONG_1));
        assertFalse(head.contains(LONG_2.substring(0, 30)));

        String tail = redactor.redact(LONG_1 + " " + LONG_2 + " " + FOOTER);
        assertFalse(tail.contains(LONG_1));
        assertFalse(tail.contains(LONG_2));
    }

    @Test
    void escapedLineBreaksInAValueAreSplit() {
        String key = String.join("\\n", HEADER, BODY_1, BODY_2, FOOTER);
        String text = "  20: int a = 1;\n  21: " + BODY_2 + "\n";

        String out = new SecretRedactor(key, List.of(), false).redact(text);

        assertEquals("  20: int a = 1;\n  21: " + SecretRedactor.SECRET + "\n", out);
    }

    @Test
    void cutOffBlockInSearchResultWithSpaceInPathIsMasked() {
        String text = "my dir/k.pem:1: " + HEADER + "\nmy dir/k.pem:2: " + BODY_1 + "\nmy dir/k.pem:3: " + BODY_2 + "\n";

        String out = new SecretRedactor(null, List.of(), false).redact(text);

        assertFalse(out.contains(BODY_1));
        assertFalse(out.contains(BODY_2));
    }

    @Test
    void longSpacedLineAfterALoneHeaderDoesNotStallRedaction() {
        String spaced = "A ".repeat(100_000);
        SecretRedactor redactor = new SecretRedactor("group-value-1", List.of(), false);

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            redactor.redact(HEADER + spaced);
            redactor.redact(spaced + FOOTER);
        });
    }

    @Test
    void bodyOnTheHeaderLineOfAPairedBlockIsMasked() {
        String concatenated = "\"" + HEADER + "\\n" + BODY_1 + "\\n\" +\n\"" + BODY_2 + "\\n\" +\n\"" + FOOTER + "\"\n";
        String searchResult = "a.json:1: {\"key\": \"" + HEADER + "\\n" + BODY_1 + "\\n" + BODY_2 + CLIPPED
                + "\nb.txt:4: unrelated\nc.pem:28: " + FOOTER + "\n";

        for (String value : Arrays.asList(null, HEADER)) {
            for (String text : List.of(concatenated, searchResult)) {
                String out = new SecretRedactor(value, List.of(), false).redact(text);

                assertFalse(out.contains(BODY_1), text);
                assertFalse(out.contains(BODY_2), text);
            }
        }
    }

    @Test
    void armorHeadersAndBodyOnOneLineAreMasked() {
        SecretRedactor redactor = new SecretRedactor(null, List.of(), false);

        for (String text : List.of(
                PGP_HEADER + " Version: GnuPG v2 " + BODY_1 + " " + BODY_2 + CLIPPED,
                HEADER + " Proc-Type: 4,ENCRYPTED DEK-Info: AES-128-CBC,AB12 " + BODY_1 + " " + BODY_2 + CLIPPED)) {
            String out = redactor.redact(text);

            assertFalse(out.contains(BODY_1), text);
            assertFalse(out.contains(BODY_2), text);
            assertTrue(out.contains(SecretRedactor.OTHER_SECRET), text);
            assertTrue(out.endsWith(CLIPPED), text);
        }
    }

    @Test
    void bodyLineEndingInASemicolonIsMasked() {
        String out = new SecretRedactor(null, List.of(), false)
                .redact(HEADER + "\n" + LONG_1 + ";\n" + LONG_2 + ";\nint port = 5432;\n" + BODY_1 + "\n");

        assertFalse(out.contains(LONG_1));
        assertFalse(out.contains(LONG_2));
        assertTrue(out.contains("int port = 5432;"));
        assertTrue(out.contains(BODY_1));
    }

    @Test
    void loneCarriageReturnAndDoubleEscapedBreaksSplitAValue() {
        for (String separator : List.of("\r", "\\r", "\\\\n", "\\\\r\\\\n")) {
            String key = HEADER + "\n" + String.join(separator, BODY_1, BODY_2, FOOTER);
            String text = "  20: int a = 1;\n  21: " + BODY_1 + "\n";

            String out = new SecretRedactor(key, List.of(), false).redact(text);

            assertEquals("  20: int a = 1;\n  21: " + SecretRedactor.SECRET + "\n", out, separator);
        }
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
