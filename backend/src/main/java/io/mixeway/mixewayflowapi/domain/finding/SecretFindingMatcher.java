package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.Finding;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * Pairs the secrets a scan reports with the rows a branch already has, so that a re-run finds the same row again.
 * One row is one secret value at one place: the value decides first and the line only tells occurrences apart.
 * The severity in force plays no part, as an assessment may have lowered it; the scanner's one does.
 *
 * <p>Findings not saved yet are all equal to each other, so they are told apart by instance throughout.</p>
 */
final class SecretFindingMatcher {

    /**
     * paired: reported finding to its row (an identity map);
     * relocated: reported findings whose row moves to their location;
     * unmatchedRows: rows the scan did not report.
     */
    record Match(Map<Finding, Finding> paired, Set<Finding> relocated, List<Finding> unmatchedRows) {
    }

    /** Which row stands for a finding when several could: one still reported before a removed one, then the oldest. */
    private static final Comparator<Finding> PREFERRED_ROW = Comparator
            .<Finding, Boolean>comparing(row -> row.getStatus() == Finding.Status.REMOVED)
            .thenComparingLong(Finding::getId);

    /** Occurrences in the order they appear in the file; a location without a line number comes last. */
    private static final Comparator<Finding> BY_LINE = Comparator
            .comparing((Finding finding) -> lineOf(finding.getLocation()), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Finding::getLocation, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparingLong(Finding::getId);

    /** What two findings must share at every step, plus the value for pairing by value alone. */
    private record Identity(Long vulnerabilityId, Finding.Severity scannerSeverity, String fingerprint) {
    }

    private final Map<Finding, Finding> paired = new IdentityHashMap<>();
    private final Set<Finding> relocated = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Finding> takenRows = Collections.newSetFromMap(new IdentityHashMap<>());

    private SecretFindingMatcher() {
    }

    static Match match(List<Finding> scanned, List<Finding> rows) {
        SecretFindingMatcher matcher = new SecretFindingMatcher();
        // The same value where it was.
        matcher.pairAtSameLocation(scanned, rows,
                (finding, row) -> hasFingerprint(finding) && finding.getFingerprint().equals(row.getFingerprint()));
        // The same value on another line.
        matcher.pairByValue(scanned, rows);
        // Nothing to compare the values by, so the place has to do.
        matcher.pairAtSameLocation(scanned, rows,
                (finding, row) -> !hasFingerprint(finding) || !hasFingerprint(row));
        return new Match(matcher.paired, matcher.relocated,
                rows.stream().filter(row -> !matcher.takenRows.contains(row)).toList());
    }

    private void pairAtSameLocation(List<Finding> scanned, List<Finding> rows, BiPredicate<Finding, Finding> sameValue) {
        for (Finding finding : scanned) {
            if (paired.containsKey(finding)) {
                continue;
            }
            rows.stream()
                    .filter(row -> !takenRows.contains(row)
                            && sameVulnerabilityAndSeverity(finding, row)
                            && Objects.equals(finding.getLocation(), row.getLocation())
                            && sameValue.test(finding, row))
                    .min(PREFERRED_ROW)
                    .ifPresent(row -> pair(finding, row));
        }
    }

    /**
     * A value that moved takes its row along. When it occurs several times they are paired in line order, and only
     * when as many occurrences are reported as there are rows: otherwise there is no telling which one is which,
     * and guessing could hand an assessment to the wrong occurrence. Removed rows count only when no live one is left.
     */
    private void pairByValue(List<Finding> scanned, List<Finding> rows) {
        Map<Identity, List<Finding>> appeared = new LinkedHashMap<>();
        for (Finding finding : scanned) {
            if (!paired.containsKey(finding) && hasFingerprint(finding)) {
                appeared.computeIfAbsent(identityOf(finding), identity -> new ArrayList<>()).add(finding);
            }
        }
        Map<Identity, List<Finding>> disappeared = new LinkedHashMap<>();
        for (Finding row : rows) {
            if (!takenRows.contains(row) && hasFingerprint(row)) {
                disappeared.computeIfAbsent(identityOf(row), identity -> new ArrayList<>()).add(row);
            }
        }
        appeared.forEach((identity, findings) -> {
            List<Finding> candidates = disappeared.getOrDefault(identity, List.of());
            List<Finding> alive = candidates.stream().filter(row -> row.getStatus() != Finding.Status.REMOVED).toList();
            List<Finding> movable = alive.isEmpty() ? candidates : alive;
            if (findings.size() != movable.size()) {
                return;
            }
            List<Finding> orderedFindings = findings.stream().sorted(BY_LINE).toList();
            List<Finding> orderedRows = movable.stream().sorted(BY_LINE).toList();
            for (int i = 0; i < orderedFindings.size(); i++) {
                pair(orderedFindings.get(i), orderedRows.get(i));
                relocated.add(orderedFindings.get(i));
            }
        });
    }

    private void pair(Finding finding, Finding row) {
        paired.put(finding, row);
        takenRows.add(row);
    }

    private static boolean sameVulnerabilityAndSeverity(Finding finding, Finding row) {
        return Objects.equals(vulnerabilityIdOf(finding), vulnerabilityIdOf(row))
                && finding.getScannerSeverity() == row.getScannerSeverity();
    }

    private static Identity identityOf(Finding finding) {
        return new Identity(vulnerabilityIdOf(finding), finding.getScannerSeverity(), finding.getFingerprint());
    }

    private static Long vulnerabilityIdOf(Finding finding) {
        return finding.getVulnerability() == null ? null : finding.getVulnerability().getId();
    }

    private static boolean hasFingerprint(Finding finding) {
        return finding.getFingerprint() != null && !finding.getFingerprint().isEmpty();
    }

    /** The line of a {@code file:line} location, or null when the location has another form. */
    private static BigInteger lineOf(String location) {
        if (FindingFingerprint.fileOf(location) == null) {
            return null;
        }
        return new BigInteger(location.substring(location.lastIndexOf(':') + 1));
    }
}
