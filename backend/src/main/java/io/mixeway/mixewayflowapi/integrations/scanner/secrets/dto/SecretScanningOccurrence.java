package io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto;

/**
 * One open secret scanning alert at one commit, file and line. The location shown is the file and line, as Gitleaks
 * records it. The commit stays in {@link #placeKey()} and in the explanation fingerprint.
 */
public record SecretScanningOccurrence(SecretScanningAlert alert, String commitSha, String path, int line) {
    private static final int LOCATION_LIMIT = 200;

    /** {@code path:line}, shortened in the path so the line stays. The commit is not part of the location. */
    public String location() {
        String normalized = normalizedPath(path);
        if (normalized == null || line <= 0) {
            return null;
        }
        String suffix = ":" + line;
        if (normalized.length() + suffix.length() <= LOCATION_LIMIT) {
            return normalized + suffix;
        }
        int keep = LOCATION_LIMIT - suffix.length();
        if (keep <= 0) {
            return null;
        }
        return normalized.substring(0, keep) + suffix;
    }

    /** {@code commit:path:line}, the value a secret is compared by. */
    public String placeKey() {
        String commit = commitSha == null ? null : commitSha.trim().toLowerCase();
        String normalized = normalizedPath(path);
        if (commit == null || !commit.matches("[0-9a-f]{40}") || normalized == null || line <= 0) {
            return null;
        }
        return commit + ":" + normalized + ":" + line;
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
