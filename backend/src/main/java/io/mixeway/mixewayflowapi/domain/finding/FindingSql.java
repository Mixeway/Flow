package io.mixeway.mixewayflowapi.domain.finding;

/**
 * SQL fragments that decide what a finding is, shared by the daily snapshot and the statistics so that both
 * count the same findings as exploitable, open or past the SLA.
 */
public final class FindingSql {

    /** How a secret whose rule has no description is named: this prefix and the rule. */
    public static final String SECRET_RULE_PREFIX = "Secret matched by rule ";

    /** Rule ids are cut to this length, so the name fits the vulnerability's name column. */
    public static final int SECRET_RULE_MAX_LENGTH = 150;

    /**
     * The rule of the secret {@code f}, from the Gitleaks fingerprint its explanation ends with
     * ({@code [commit:]file:rule:line}); NULL when it is not there.
     */
    public static final String SECRET_RULE = "left(substring(f.explanation from ':([^:[:space:]]+):[0-9]+[[:space:]]*$'), "
            + SECRET_RULE_MAX_LENGTH + ")";

    /** Findings of a vulnerability with an EPSS percentile at least this high count as exploitable. */
    public static final double EXPLOITABLE_EPSS_PERCENTILE = 0.9;

    /** {@code f} is open: reported by the last scan and neither fixed nor suppressed. */
    public static final String OPEN = "f.status IN ('NEW', 'EXISTING')";

    /**
     * The vulnerability {@code v} has a known exploit or a high EPSS percentile. Scanners report the
     * percentile either as a fraction or in percent; both are read as a fraction.
     */
    public static final String EXPLOITABLE = "(COALESCE(v.exploit_exists, FALSE) OR "
            + "CASE WHEN v.epss_percentile > 1 THEN v.epss_percentile / 100 ELSE v.epss_percentile END >= "
            + EXPLOITABLE_EPSS_PERCENTILE + ")";

    /** When the finding {@code f} is due under its SLA; NULL when its severity has none. */
    public static final String SLA_DUE = "(f.inserted_date + sla.days * INTERVAL '1 day')";

    /** From when the finding {@code f} is at risk of missing its SLA; NULL when its severity has none. */
    public static final String SLA_AT_RISK_FROM = "(f.inserted_date + (sla.days - sla.at_risk_days) * INTERVAL '1 day')";

    private FindingSql() {
    }

    /**
     * Joins as {@code sla} the SLA of the finding {@code f} for its severity: the team's own when it has one, else
     * the global one for assets of its criticality, else the global one.
     *
     * @param teamId      SQL expression of the id of the team the finding belongs to
     * @param criticality SQL expression of the criticality of the repository or subscription it was found in
     */
    public static String slaJoin(String teamId, String criticality) {
        return """
            LEFT JOIN LATERAL (SELECT p.days, p.at_risk_days
                                 FROM sla_policy p
                                WHERE p.severity = f.severity
                                  AND (p.team_id = %s OR (p.team_id IS NULL AND (p.criticality IS NULL OR p.criticality = %s)))
                                ORDER BY p.team_id NULLS LAST, p.criticality NULLS LAST
                                LIMIT 1) sla ON TRUE
            """.formatted(teamId, criticality);
    }
}
