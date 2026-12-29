package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Reads the lines around a reported place, from the checkout or from the commit that held it, already masked. */
@Component
class SecretContextReader {

    static final String UNAVAILABLE = "context unavailable";

    private static final int MAX_FILE_BYTES = 1 << 20;
    private static final int MAX_LINE_CHARS = 400;
    private static final int GIT_TIMEOUT_SECONDS = 20;
    private static final Pattern COMMIT = Pattern.compile("[0-9a-fA-F]{7,40}");
    private static final Pattern LINE_NUMBER = Pattern.compile("(\\d{1,9})\\| ");

    /** Like {@link #around(String, SecretEvidence.Place, boolean, int, SecretMask)}, for a scan that withholds no line. */
    String around(String repoDir, SecretEvidence.Place place, boolean inHead, int radius, SecretRedactor redactor) {
        return around(repoDir, place, inHead, radius, new SecretMask(redactor));
    }

    /**
     * A block of numbered lines under a header with the file and the range. It comes from the working tree when inHead
     * and the file exists there, otherwise from the place's commit, which the header then says; the block says
     * "context unavailable" when neither can be read.
     */
    String around(String repoDir, SecretEvidence.Place place, boolean inHead, int radius, SecretMask mask) {
        String header = mask.redact("File: " + place.file());
        Path root = realPath(repoDir);
        Path relative = relativePath(place.file());
        if (root == null || relative == null) {
            return header + " — " + UNAVAILABLE;
        }
        Path file = inHead ? fileInCheckout(root, relative) : null;
        String content = file != null ? textOf(file) : committedText(root, relative, place.commit());
        String origin = file != null ? "working tree"
                : "as of commit " + place.commit() + ", not the current checkout";
        String window = content == null ? null : window(content, place, radius, mask);
        return window == null
                ? header + " — " + UNAVAILABLE
                : header + " (" + origin + ")\n" + window;
    }

    /**
     * The texts of the given lines, unmasked: from the commit, or from the working tree when none is given. A line that
     * cannot be read, for whatever reason, a malformed commit included, is missing from the result.
     */
    Map<Integer, String> linesAt(String repoDir, String file, String commit, Collection<Integer> numbers) {
        Path root = realPath(repoDir);
        Path relative = relativePath(file);
        if (root == null || relative == null) {
            return Map.of();
        }
        String content;
        if (commit != null && !commit.isBlank()) {
            content = committedText(root, relative, commit);
        } else {
            Path inCheckout = fileInCheckout(root, relative);
            content = inCheckout == null ? null : textOf(inCheckout);
        }
        if (content == null) {
            return Map.of();
        }
        String[] lines = linesOf(content);
        return numbers.stream()
                .distinct()
                .filter(number -> number >= 1 && number <= lines.length)
                .collect(Collectors.toMap(number -> number, number -> lines[number - 1]));
    }

    // The window

    /** The whole content is masked before the lines are picked: a key's header may stand outside the window. */
    private static String window(String content, SecretEvidence.Place place, int radius, SecretMask mask) {
        String[] lines = linesOf(content);
        int center = Math.max(1, place.line());
        if (center > lines.length) {
            return null;
        }
        StringBuilder numbered = new StringBuilder(content.length() + lines.length * 8);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].endsWith("\r") ? lines[i].substring(0, lines[i].length() - 1) : lines[i];
            numbered.append(i == 0 ? "" : "\n").append(i + 1).append("| ").append(line);
        }
        List<String> kept = linesBetween(mask.redactLines(place.file(), numbered.toString()),
                center - radius, center + radius);
        return String.join("\n", kept);
    }

    /** Masking a block of lines leaves one line with the first number, which then stands for all of them. */
    private static List<String> linesBetween(String numbered, int first, int last) {
        String[] lines = numbered.split("\n", -1);
        int[] starts = new int[lines.length];
        for (int i = 0; i < lines.length; i++) {
            Matcher number = LINE_NUMBER.matcher(lines[i]);
            starts[i] = number.lookingAt() ? Integer.parseInt(number.group(1)) : i == 0 ? 1 : starts[i - 1] + 1;
        }
        List<String> kept = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            int end = i + 1 < lines.length ? starts[i + 1] - 1 : Integer.MAX_VALUE;
            if (starts[i] <= last && end >= first) {
                kept.add(clip(lines[i]));
            }
        }
        return kept;
    }

    /** A line break at the end starts no further line, and an empty content has none. */
    private static String[] linesOf(String content) {
        return content.isEmpty() ? new String[0]
                : (content.endsWith("\n") ? content.substring(0, content.length() - 1) : content).split("\n", -1);
    }

    private static String clip(String line) {
        return line.length() <= MAX_LINE_CHARS ? line : line.substring(0, MAX_LINE_CHARS) + " …(truncated)";
    }

    // The checkout

    private static Path realPath(String repoDir) {
        try {
            return repoDir == null || repoDir.isBlank() ? null : Path.of(repoDir).toRealPath();
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /** The path when it is relative, stays inside the repository and does not lead into Git's own data. */
    private static Path relativePath(String file) {
        if (file == null || file.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(file);
            Path normalized = path.normalize();
            boolean inside = !path.isAbsolute() && !normalized.toString().isEmpty() && !normalized.startsWith("..");
            return inside && !isGitData(normalized) ? normalized : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static boolean isGitData(Path path) {
        for (Path part : path) {
            if (part.toString().equalsIgnoreCase(".git")) {
                return true;
            }
        }
        return false;
    }

    private static Path fileInCheckout(Path root, Path relative) {
        try {
            Path file = root.resolve(relative);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            Path real = file.toRealPath();
            return real.startsWith(root) && !isGitData(root.relativize(real)) ? real : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static String textOf(Path file) {
        try (InputStream input = Files.newInputStream(file)) {
            return decoded(input.readNBytes(MAX_FILE_BYTES + 1));
        } catch (IOException e) {
            return null;
        }
    }

    /** Null for an oversized or binary file; bytes that are not UTF-8 could keep a value from being recognised. */
    private static String decoded(byte[] content) {
        if (content.length > MAX_FILE_BYTES) {
            return null;
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
            return text.indexOf('\0') >= 0 ? null : text;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    // The commit

    private static boolean isCommit(String commit) {
        return commit != null && COMMIT.matcher(commit).matches();
    }

    private static String committedText(Path root, Path relative, String commit) {
        if (!isCommit(commit)) {
            return null;
        }
        String object = commit + ":" + relative.toString().replace('\\', '/');
        ProcessBuilder command = new ProcessBuilder("git", "show", "--no-textconv", object)
                .directory(root.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process;
        try {
            process = command.start();
        } catch (IOException e) {
            return null;
        }
        // Ending the process also ends a read that waits for its output.
        CompletableFuture<Void> timeout = CompletableFuture.runAsync(process::destroyForcibly,
                CompletableFuture.delayedExecutor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        try (InputStream output = process.getInputStream()) {
            byte[] content = output.readNBytes(MAX_FILE_BYTES + 1);
            boolean complete = content.length <= MAX_FILE_BYTES
                    && process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS) && process.exitValue() == 0;
            return complete ? decoded(content) : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            timeout.cancel(false);
            process.destroyForcibly();
        }
    }
}
