package io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto;

/**
 * One open secret scanning alert at one commit, file and line. The key keeps the whole path:
 * {@code abae2f441c27d6089c37417ebd0dff49727ecd50:src/main/app.py:181}.
 */
public record SecretScanningOccurrence(SecretScanningAlert alert, String commitSha, String path, int line) {
    private static final int LOCATION_LIMIT = 200;

    /** {@code commit:path:line}, shortened in the path so the commit and the line stay. */
    public String location() {
        String commit = commitSha == null ? null : commitSha.trim().toLowerCase();
        String normalized = normalizedPath(path);
        if (commit == null || commit.isEmpty() || normalized == null || line <= 0) {
            return null;
        }
        String prefix = commit + ":";
        String suffix = ":" + line;
        if (prefix.length() + normalized.length() + suffix.length() <= LOCATION_LIMIT) {
            return prefix + normalized + suffix;
        }
        int keep = LOCATION_LIMIT - prefix.length() - suffix.length();
        if (keep <= 0) {
            return null;
        }
        return prefix + normalized.substring(0, keep) + suffix;
    }

    /** Slashes one way, without a leading {@code ./} or {@code /}. The directories stay. */
    public static String normalizedPath(String path) {
        if (path == null) {
            return null;
        }
        String normalized = path.trim().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.isEmpty() ? null : normalized;
    }
}
