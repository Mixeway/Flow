package io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto;

import io.mixeway.mixewayflowapi.db.entity.Finding;

/**
 * A secret finding with what the scanner knew about it and the {@link Finding} does not keep. It lives in memory
 * only, for the time of the scan. {@link #toString()} leaves out the value and the matched text, so that a
 * candidate can never leak them into a log.
 */
public record SecretCandidate(Finding finding, String secret, String match, String file, int line,
                              String commit, String commitDate, String ruleId, Double entropy, Origin origin) {

    /** Which scanner reported the secret. */
    public enum Origin { GITLEAKS, GITHUB }

    @Override
    public String toString() {
        return "SecretCandidate[file=" + file + ", line=" + line + ", ruleId=" + ruleId + ", origin=" + origin + "]";
    }
}
