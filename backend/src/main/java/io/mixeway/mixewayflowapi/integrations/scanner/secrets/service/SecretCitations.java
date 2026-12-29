package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Citation;

import java.io.IOError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the evidence a model cites into places of the checkout. Whether two spellings name the same file is a
 * question for the file system, so an entry counts only when it leads to a file that is there. The entries are the
 * model's text, so the work spent on them is bounded and nothing outside the checkout is opened.
 */
public final class SecretCitations {

    private static final int MAX_ENTRIES = 20;
    private static final int MAX_ENTRY_CHARS = 500;
    private static final int MAX_SPELLINGS = 12;
    private static final long MAX_COUNTED_BYTES = 1 << 20;

    /** A colon that a line number follows. */
    private static final Pattern LINE_COLON = Pattern.compile(":(?=[\\s\\p{Z}]*(?:#?[Ll])?\\p{Nd})");
    private static final Pattern NUMBER = Pattern.compile("\\p{Nd}+");

    private SecretCitations() {
    }

    /** The citations of the entries that name a file of the checkout; the others are dropped. */
    public static List<Citation> resolve(List<String> evidenceEntries, String repoDir) {
        if (evidenceEntries == null || repoDir == null || repoDir.isBlank()) {
            return List.of();
        }
        Path given;
        Path root;
        try {
            given = Path.of(repoDir).toAbsolutePath().normalize();
            root = given.toRealPath();
        } catch (IOException | RuntimeException | IOError e) {
            return List.of();
        }
        return evidenceEntries.stream()
                .limit(MAX_ENTRIES)
                .filter(Objects::nonNull)
                .map(entry -> entry.substring(0, Math.min(entry.length(), MAX_ENTRY_CHARS)))
                .map(entry -> citationIn(entry, root, given))
                .flatMap(Optional::stream)
                .toList();
    }

    /** The first colon, from the left, whose text before it names a file decides what the entry cites. */
    private static Optional<Citation> citationIn(String entry, Path root, Path given) {
        try {
            Set<String> tried = new LinkedHashSet<>();
            Matcher colon = LINE_COLON.matcher(entry);
            while (colon.find()) {
                for (String spelling : spellings(entry.substring(0, colon.start()))) {
                    if (tried.size() < MAX_SPELLINGS && tried.add(spelling)) {
                        Path file = fileAt(spelling, root, given);
                        if (file != null) {
                            return lines(entry.substring(colon.end()), root, file);
                        }
                    }
                }
            }
            return Optional.empty();
        } catch (IOException | RuntimeException | IOError e) {
            return Optional.empty();
        }
    }

    // The path

    /** What the path text may stand for, the most literal reading first: a file may well be called "[slug].ts". */
    private static List<String> spellings(String pathText) {
        String whole = trimmed(pathText);
        List<String> spellings = new ArrayList<>(List.of(whole, lastToken(whole)));
        addEach(spellings, SecretCitations::unquoted);
        addEach(spellings, SecretCitations::unbracketed);
        // Quotes inside brackets show only once the brackets are gone.
        spellings.addAll(spellings.subList(4, spellings.size()).stream().map(SecretCitations::unquoted).toList());
        return spellings.stream().filter(spelling -> !spelling.isEmpty()).distinct().toList();
    }

    private static void addEach(List<String> spellings, UnaryOperator<String> reading) {
        spellings.addAll(spellings.stream().map(reading).toList());
    }

    private static String lastToken(String text) {
        int from = text.length();
        while (from > 0 && !isSpace(text.charAt(from - 1))) {
            from--;
        }
        return trimmed(text.substring(from));
    }

    private static String unquoted(String text) {
        int from = 0;
        int to = text.length();
        while (from < to && isQuote(text.charAt(from))) {
            from++;
        }
        while (to > from && isQuote(text.charAt(to - 1))) {
            to--;
        }
        return trimmed(text.substring(from, to));
    }

    /** One opening bracket less, and its closing one when the text has it: it may stand after the line. */
    private static String unbracketed(String text) {
        if (!text.startsWith("[") && !text.startsWith("(")) {
            return text;
        }
        String closing = text.startsWith("[") ? "]" : ")";
        return trimmed(text.substring(1, text.endsWith(closing) ? text.length() - 1 : text.length()));
    }

    private static String trimmed(String text) {
        int from = 0;
        int to = text.length();
        while (from < to && isBlankOrInvisible(text.charAt(from))) {
            from++;
        }
        while (to > from && isBlankOrInvisible(text.charAt(to - 1))) {
            to--;
        }
        return text.substring(from, to);
    }

    private static boolean isSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean isBlankOrInvisible(char c) {
        return isSpace(c) || Character.getType(c) == Character.FORMAT;
    }

    private static boolean isQuote(char c) {
        return c == '"' || c == '\'' || c == '`' || c == '*';
    }

    /**
     * The regular file of the checkout a spelling names, under the name the file system gives it; null when there is
     * none, or when a symbolic link is on the way.
     */
    private static Path fileAt(String spelling, Path root, Path given) throws IOException {
        Path path = Path.of(spelling.replace('\\', '/'));
        if (path.isAbsolute()) {
            Path absolute = path.normalize();
            Path base = absolute.startsWith(root) ? root : given;
            if (!absolute.startsWith(base)) {
                return null;
            }
            path = base.relativize(absolute);
        }
        Path file = root.resolve(path).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            return null;
        }
        Path current = root;
        for (Path part : root.relativize(file)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) {
                return null;
            }
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        // Gives the letter case on disk where the file system ignores it.
        Path real = file.toRealPath(LinkOption.NOFOLLOW_LINKS);
        return real.startsWith(root) ? real : null;
    }

    // The lines

    /**
     * Every number after the path widens the range, whatever separates them, so that no way of writing several lines
     * has to be known. The first one is the cited line and has to exist in the file.
     */
    private static Optional<Citation> lines(String rest, Path root, Path file) throws IOException {
        List<Integer> numbers = NUMBER.matcher(rest).results().map(match -> value(match.group())).toList();
        if (numbers.isEmpty() || numbers.get(0) < 1
                || Files.size(file) <= MAX_COUNTED_BYTES && numbers.get(0) > lineCount(file)) {
            return Optional.empty();
        }
        var lines = numbers.stream().mapToInt(Integer::intValue).filter(number -> number >= 1).summaryStatistics();
        String name = root.relativize(file).toString().replace('\\', '/');
        return Optional.of(new Citation(name, lines.getMin(), lines.getMax()));
    }

    /** A number of any script's digits; one too long to be a line counts as the largest there is. */
    private static int value(String digits) {
        if (digits.codePointCount(0, digits.length()) > 9) {
            return Integer.MAX_VALUE;
        }
        return digits.codePoints().reduce(0, (number, digit) -> number * 10 + Character.digit(digit, 10));
    }

    private static int lineCount(Path file) throws IOException {
        byte[] content = Files.readAllBytes(file);
        int lines = 0;
        for (byte b : content) {
            if (b == '\n') {
                lines++;
            }
        }
        return content.length > 0 && content[content.length - 1] != '\n' ? lines + 1 : lines;
    }
}
