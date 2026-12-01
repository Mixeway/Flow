package io.mixeway.mixewayflowapi.api.stats.v2;

import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.BreakdownRow;
import io.mixeway.mixewayflowapi.api.stats.v2.StatsV2Dtos.FindingRow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The statistics as CSV (RFC 4180). A value a spreadsheet would read as a formula (starting with = + - @, a tab or
 * a carriage return) is prefixed with an apostrophe: finding texts come from scanned code and must not run as one.
 */
final class StatsCsv {

    private StatsCsv() {
    }

    static String findings(List<FindingRow> rows) {
        List<String> lines = new ArrayList<>();
        lines.add(line("id", "severity", "vulnerability", "repository", "team", "branch", "source", "status", "location",
                "first_found", "resolved_at", "suppressed_at", "suppressed_reason", "sla_due", "age_days"));
        for (FindingRow row : rows) {
            lines.add(line(row.id(), row.severity(), row.vulnerability(), row.repositoryName(), row.teamName(),
                    row.branchName(), row.source(), row.status(), row.location(), row.firstSeen(), row.resolvedAt(),
                    row.suppressedAt(), row.suppressedReason(), row.slaDue(), row.ageDays()));
        }
        return String.join("\r\n", lines) + "\r\n";
    }

    static String breakdown(List<BreakdownRow> rows) {
        List<String> lines = new ArrayList<>();
        lines.add(line("key", "name", "team", "owasp_category", "criticality", "open", "critical", "high", "medium", "low_and_info",
                "exploitable", "past_sla", "risk_score", "affected_repositories", "new", "fixed", "mttr_days"));
        for (BreakdownRow row : rows) {
            lines.add(line(row.key(), row.label(), row.teamName(), row.owaspCategory(), row.criticality(), row.open(), row.critical(),
                    row.high(), row.medium(), row.low(), row.exploitable(), row.breached(), row.riskScore(),
                    row.affectedRepositories(), row.introduced(), row.fixed(), row.mttrDays()));
        }
        return String.join("\r\n", lines) + "\r\n";
    }

    private static String line(Object... values) {
        return Arrays.stream(values).map(StatsCsv::cell).collect(Collectors.joining(","));
    }

    static String cell(Object value) {
        if (value == null) {
            return "";
        }
        String text = value.toString();
        if (!(value instanceof Number) && !text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            text = "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
