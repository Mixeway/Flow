package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.domain.vulnerability.CweIds;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatsCsvTest {

    @Test
    void valuesAreQuotedWhenTheyHoldSeparators() {
        assertEquals("plain", StatsCsv.cell("plain"));
        assertEquals("\"a,b\"", StatsCsv.cell("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", StatsCsv.cell("say \"hi\""));
        assertEquals("\"two\nlines\"", StatsCsv.cell("two\nlines"));
        assertEquals("", StatsCsv.cell(null));
    }

    @Test
    void textThatASpreadsheetWouldRunIsDefused() {
        assertEquals("'=1+1", StatsCsv.cell("=1+1"));
        assertEquals("\"'=HYPERLINK(\"\"http://x\"\")\"", StatsCsv.cell("=HYPERLINK(\"http://x\")"));
        assertEquals("'+1", StatsCsv.cell("+1"));
        assertEquals("'@SUM(A1)", StatsCsv.cell("@SUM(A1)"));
        assertEquals("-3", StatsCsv.cell(-3), "Numbers stay numbers");
    }

    @Test
    void cweIdsAreReadAsScannersWriteThem() {
        assertEquals(Set.of(79, 89, 22, 1004), CweIds.parse(List.of("CWE-79", "cwe-89: SQL Injection", "22", "CWE 1004")));
        assertEquals(Set.of(), CweIds.parse(Arrays.asList(null, "", "not a cwe", "CWE-0")));
        assertEquals(Set.of(), CweIds.parse(null));
    }
}
