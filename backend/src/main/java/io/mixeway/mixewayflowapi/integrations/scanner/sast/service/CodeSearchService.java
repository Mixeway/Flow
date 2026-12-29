package io.mixeway.mixewayflowapi.integrations.scanner.sast.service;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * Language-agnostic, read-only repository search used by the agentic SAST verifier.
 * <p>
 * The LLM can call {@link #searchRepo} to locate where a flagged value originates
 * (definitions, assignments, call sites) and {@link #readFile} to inspect the
 * surrounding code. All access is confined to the scanned repository directory and
 * every result is size-capped to protect the token budget.
 */
@Component
@Log4j2
public class CodeSearchService {

    private static final int MAX_MATCHES = 40;
    private static final int MAX_MATCHES_PER_FILE = 6;
    private static final int MAX_FILES_TO_SCAN = 5000;
    private static final long MAX_FILE_BYTES = 1024L * 1024L;
    private static final int MAX_READ_LINES = 120;
    private static final int MAX_LINE_LENGTH = 400;

    private static final Set<String> SKIP_DIRS = Set.of(
            ".git", ".hg", ".svn", "node_modules", "dist", "build", "out",
            ".venv", "venv", "env", "__pycache__", "target", ".idea", ".gradle",
            "coverage", ".tox", "site-packages", "vendor", ".next", ".cache");

    private static final Set<String> SOURCE_EXT = Set.of(
            "py", "java", "js", "jsx", "ts", "tsx", "mjs", "cjs", "rb", "go", "php",
            "cs", "rs", "swift", "kt", "kts", "scala", "groovy", "c", "cc", "cpp",
            "cxx", "h", "hh", "hpp", "m", "mm", "vue", "svelte", "html", "htm", "xhtml", "erb",
            "ejs", "tpl", "twig", "pl", "pm", "sh", "bash",
            // Server-side view templates: XSS verdicts depend on how a model attribute is rendered,
            // so the model must be able to grep for `${attr}` / `th:utext` / `<c:out>` in these.
            "jsp", "jspx", "tag", "tagx", "ftl", "ftlh", "vm", "hbs", "mustache",
            "jinja", "jinja2", "j2", "haml", "slim", "cshtml", "razor",
            "yml", "yaml", "properties", "json", "xml", "toml", "ini", "cfg", "conf", "env");

    /** Generated lockfiles match almost any identifier and would crowd real code out of the capped results. */
    private static final Set<String> SKIP_FILES = Set.of(
            "package-lock.json", "npm-shrinkwrap.json", "pnpm-lock.yaml", "composer.lock", "packages.lock.json");

    private static final int MAX_FOUND_FILES = 40;

    private static final String SEARCH_STOPPED = "Search stopped: the pattern took too long to match.";

    /** How long one search may match before it is stopped; not final for the tests only. */
    Duration searchTimeLimit = Duration.ofSeconds(15);

    /**
     * Search source files under {@code repoDir} for a regex (or literal fallback) pattern.
     *
     * @param pathGlob optional filename glob filter (e.g. {@code *.py}); may be null/blank
     * @return formatted {@code path:line: content} matches, or a short status message
     */
    public String searchRepo(String repoDir, String pattern, String pathGlob) {
        if (repoDir == null || repoDir.isBlank()) {
            return "Repository directory is not available.";
        }
        if (pattern == null || pattern.isBlank()) {
            return "No results (empty search pattern).";
        }

        Path base;
        try {
            base = Path.of(repoDir).toRealPath();
        } catch (IOException e) {
            return "Repository directory is not accessible.";
        }

        Pattern regex;
        try {
            regex = Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            regex = Pattern.compile(Pattern.quote(pattern));
        }

        PathMatcher globMatcher = null;
        if (pathGlob != null && !pathGlob.isBlank()) {
            try {
                globMatcher = FileSystems.getDefault().getPathMatcher("glob:" + pathGlob.trim());
            } catch (Exception ignored) {
                // Invalid glob: ignore the filter rather than failing the search.
            }
        }

        record MatchEntry(String relPath, int lineNo, String lineText) {}
        List<MatchEntry> matches = new java.util.ArrayList<>();
        SearchGuard guard = new SearchGuard(searchTimeLimit);
        int scannedFiles = 0;
        try (Stream<Path> walk = Files.walk(base)) {
            Iterator<Path> it = walk.iterator();
            while (it.hasNext() && matches.size() < MAX_MATCHES && scannedFiles < MAX_FILES_TO_SCAN) {
                Path p = it.next();
                if (Files.isSymbolicLink(p) || Files.isDirectory(p)) continue;
                if (isSkipped(base, p)) continue;
                if (!isSource(p)) continue;
                Path relPath = base.relativize(p);
                if (globMatcher != null
                        && !globMatcher.matches(relPath)
                        && !globMatcher.matches(relPath.getFileName())) continue;
                try {
                    if (Files.size(p) > MAX_FILE_BYTES) continue;
                } catch (IOException e) {
                    continue;
                }
                scannedFiles++;

                List<String> lines;
                try {
                    lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    continue;
                }

                String rel = relPath.toString().replace('\\', '/');
                int perFile = 0;
                for (int i = 0; i < lines.size() && matches.size() < MAX_MATCHES && perFile < MAX_MATCHES_PER_FILE; i++) {
                    if (regex.matcher(guard.watch(lines.get(i))).find()) {
                        matches.add(new MatchEntry(rel, i + 1, clip(lines.get(i).trim())));
                        perFile++;
                    }
                }
            }
        } catch (IOException e) {
            return "Search failed: " + e.getMessage();
        } catch (SearchStoppedException e) {
            log.warn("[CodeSearchService] searchRepo stopped for a pattern of {} characters", pattern.length());
            return SEARCH_STOPPED;
        } catch (Exception e) {
            // Defensive: never let a tool call bubble an exception into the LLM loop.
            // The pattern may hold a secret's value.
            log.warn("[CodeSearchService] searchRepo failed for a pattern of {} characters: {}",
                    pattern.length(), e.getMessage());
            return "Search failed unexpectedly.";
        }

        if (matches.isEmpty()) {
            return "No matches found for pattern: " + pattern;
        }

        matches.sort(java.util.Comparator
                .comparingInt((MatchEntry entry) -> pathRank(entry.relPath()))
                .thenComparing(MatchEntry::relPath)
                .thenComparingInt(MatchEntry::lineNo));

        StringBuilder sb = new StringBuilder();
        for (MatchEntry entry : matches) {
            sb.append(entry.relPath()).append(':').append(entry.lineNo()).append(": ")
                    .append(entry.lineText()).append('\n');
        }

        return "Matches (" + matches.size() + (matches.size() >= MAX_MATCHES ? "+, truncated" : "") + "):\n" + sb;
    }

    /**
     * List repository files whose path or file name matches {@code glob} (e.g. {@code application*.yml},
     * {@code src/config/*.json}). Any file type is listed; skipped directories stay skipped.
     */
    public String findFiles(String repoDir, String glob) {
        if (repoDir == null || repoDir.isBlank()) {
            return "Repository directory is not available.";
        }
        if (glob == null || glob.isBlank()) {
            return "No results (empty glob).";
        }
        Path base;
        try {
            base = Path.of(repoDir).toRealPath();
        } catch (IOException e) {
            return "Repository directory is not accessible.";
        }
        PathMatcher matcher;
        try {
            matcher = FileSystems.getDefault().getPathMatcher("glob:" + glob.trim());
        } catch (Exception e) {
            return "No results (invalid glob: " + glob + ").";
        }

        List<String> found = new java.util.ArrayList<>();
        boolean truncated = false;
        try (Stream<Path> walk = Files.walk(base)) {
            Iterator<Path> it = walk.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                if (Files.isDirectory(p) || isSkipped(base, p)) continue;
                Path relPath = base.relativize(p);
                if (!matcher.matches(relPath) && !matcher.matches(relPath.getFileName())) continue;
                if (found.size() >= MAX_FOUND_FILES) {
                    truncated = true;
                    break;
                }
                found.add(relPath.toString().replace('\\', '/'));
            }
        } catch (IOException e) {
            return "Search failed: " + e.getMessage();
        } catch (Exception e) {
            log.warn("[CodeSearchService] findFiles failed for a glob of {} characters: {}",
                    glob.length(), e.getMessage());
            return "Search failed unexpectedly.";
        }

        if (found.isEmpty()) {
            return "No matches found for glob: " + glob;
        }
        found.sort(java.util.Comparator.comparingInt(this::pathRank).thenComparing(s -> s));
        return "Files (" + found.size() + (truncated ? "+, truncated" : "") + "):\n" + String.join("\n", found) + "\n";
    }

    /**
     * Read a slice of a repository file. Path is confined to {@code repoDir}; the
     * returned span is capped at {@link #MAX_READ_LINES} lines.
     */
    public String readFile(String repoDir, String relPath, int startLine, int endLine) {
        if (repoDir == null || repoDir.isBlank()) {
            return "Repository directory is not available.";
        }
        if (relPath == null || relPath.isBlank()) {
            return "Invalid file path.";
        }

        Path base;
        Path target;
        try {
            base = Path.of(repoDir).toRealPath();
            target = base.resolve(relPath.trim()).normalize();
            if (!isReadable(base, target) || (Files.exists(target) && !isReadable(base, target.toRealPath()))) {
                return "Access denied: path is outside the repository.";
            }
        } catch (IOException e) {
            return "Path is not accessible.";
        }

        if (!Files.exists(target) || Files.isDirectory(target)) {
            return "File not found: " + relPath;
        }

        List<String> lines;
        try {
            lines = Files.readAllLines(target, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "Cannot read file: " + relPath;
        }

        if (lines.isEmpty()) {
            return relPath + " is empty.";
        }

        int start = startLine <= 0 ? 1 : startLine;
        if (start > lines.size()) {
            return "Start line " + start + " is beyond end of file (" + lines.size() + " lines).";
        }
        int end = endLine <= 0 ? lines.size() : endLine;
        if (end - start + 1 > MAX_READ_LINES) {
            end = start + MAX_READ_LINES - 1;
        }
        end = Math.min(end, lines.size());

        StringBuilder sb = new StringBuilder();
        sb.append(relPath.replace('\\', '/'))
                .append(" (lines ").append(start).append('-').append(end).append("):\n");
        for (int i = start; i <= end; i++) {
            sb.append(i).append("| ").append(clip(lines.get(i - 1))).append('\n');
        }
        return sb.toString();
    }

    /** Inside the checkout and not Git's own data, whose configuration may hold the clone URL's access token. */
    private static boolean isReadable(Path base, Path file) {
        if (!file.startsWith(base)) {
            return false;
        }
        for (Path part : base.relativize(file)) {
            if (part.toString().equalsIgnoreCase(".git")) {
                return false;
            }
        }
        return true;
    }

    private boolean isSkipped(Path base, Path file) {
        Path rel = base.relativize(file);
        for (Path part : rel) {
            if (SKIP_DIRS.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private boolean isSource(Path p) {
        String name = p.getFileName().toString();
        if (SKIP_FILES.contains(name.toLowerCase(Locale.ROOT))) {
            return false;
        }
        if (name.startsWith(".env")) {
            return true;
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return false;
        }
        return SOURCE_EXT.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /** Thrown out of a match that has to end; a regular expression offers no other way to stop it. */
    private static final class SearchStoppedException extends RuntimeException {
        private SearchStoppedException() {
            super(SEARCH_STOPPED, null, false, false);
        }
    }

    /**
     * Ends the matching of one search when its thread is interrupted or its time is up. The pattern comes from the
     * model and may backtrack for ever, but it reads the text character by character, which is where this checks.
     */
    private static final class SearchGuard {
        /** Reading the clock on every character would slow every search down. */
        private static final int CALLS_PER_CLOCK_CHECK = 4096;

        private final long startedAt = System.nanoTime();
        private final long limitNanos;
        private int calls;

        private SearchGuard(Duration limit) {
            this.limitNanos = limit.toNanos();
        }

        private CharSequence watch(String text) {
            return new WatchedText(text, this);
        }

        private void check() {
            if (Thread.currentThread().isInterrupted()
                    || (++calls % CALLS_PER_CLOCK_CHECK == 0 && System.nanoTime() - startedAt > limitNanos)) {
                throw new SearchStoppedException();
            }
        }
    }

    private record WatchedText(String text, SearchGuard guard) implements CharSequence {
        @Override
        public char charAt(int index) {
            guard.check();
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new WatchedText(text.substring(start, end), guard);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private String clip(String line) {
        if (line.length() <= MAX_LINE_LENGTH) {
            return line;
        }
        return line.substring(0, MAX_LINE_LENGTH) + " …(truncated)";
    }

    private int pathRank(String relPath) {
        String lower = relPath.toLowerCase(Locale.ROOT);
        // Prefer production sources over tests/docs for call-site and definition discovery.
        if (lower.contains("/src/main/") || lower.contains("\\src\\main\\")) {
            return 0;
        }
        if (lower.startsWith("src/") || lower.contains("/src/")
                || lower.startsWith("app/") || lower.contains("/app/")
                || lower.startsWith("lib/") || lower.contains("/lib/")) {
            return 1;
        }
        if (lower.contains("/controller/") || lower.contains("/service/")
                || lower.contains("/repository/") || lower.contains("/api/")) {
            return 2;
        }
        if (lower.contains("/test/") || lower.contains("/tests/")
                || lower.contains("/src/test/") || lower.contains("/spec/")
                || lower.contains("/docs/") || lower.contains("/examples/")
                || lower.endsWith("test.java") || lower.endsWith("tests.java")
                || lower.endsWith("_test.go") || lower.endsWith(".spec.ts")
                || lower.endsWith(".spec.js")) {
            return 4;
        }
        return 3;
    }
}
