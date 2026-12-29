package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretTriagePolicy.Citation;

import java.io.IOError;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IntSummaryStatistics;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Turns the evidence a model cites into places of the checkout. Whether two spellings name the same file is a
 * question for the file system, so an entry counts only when it leads to a file that is there, and only to one. The
 * entries are the model's text, so the work spent on them is bounded and nothing outside the checkout is opened.
 */
public final class SecretCitations {

    private static final int MAX_ENTRIES = 20;
    private static final int MAX_ENTRY_CHARS = 500;
    private static final int MAX_READINGS = 64;
    private static final int MAX_QUOTE_LAYERS = 3;
    private static final long MAX_COUNTED_BYTES = 1 << 20;

    /** A colon that a line number follows. */
    private static final Pattern LINE_COLON = Pattern.compile(":(?=[\\s\\p{Z}]*(?:#?[Ll])?\\p{Nd})");
    private static final Pattern NUMBER = Pattern.compile("\\p{Nd}+");
    /** Digit runs one character apart, as in a number written with grouped thousands. */
    private static final Pattern GROUPED_NUMBER =
            Pattern.compile("\\p{Nd}+(?:[,._'\\s\\p{Z}\\p{Cf}]\\p{Nd}+)+");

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
                // A cut entry could name another line than the one it was written with.
                .filter(entry -> entry.length() <= MAX_ENTRY_CHARS)
                .map(entry -> citationIn(entry, root, given))
                .flatMap(Optional::stream)
                .toList();
    }

    /**
     * The citation every reading of the entry agrees on. A reading is a colon that a number follows together with one
     * spelling of the text before it. A colon or a space may belong to a file's name, so no reading is preferred:
     * the entry is dropped when two of them name different files, or when there are too many to try.
     */
    private static Optional<Citation> citationIn(String entry, Path root, Path given) {
        try {
            Map<Path, Integer> lineCounts = new HashMap<>();
            IntSummaryStatistics lines = new IntSummaryStatistics();
            Path cited = null;
            int readings = 0;
            Matcher colon = LINE_COLON.matcher(entry);
            while (colon.find()) {
                List<Integer> numbers = numbers(entry.substring(colon.end()));
                for (String spelling : spellings(entry.substring(0, colon.start()))) {
                    if (++readings > MAX_READINGS) {
                        return Optional.empty();
                    }
                    Path file = fileAt(spelling, root, given);
                    if (file == null || !hasLine(file, numbers.get(0), lineCounts)) {
                        continue;
                    }
                    if (cited != null && !cited.equals(file)) {
                        return Optional.empty();
                    }
                    cited = file;
                    numbers.stream().filter(number -> number >= 1).forEach(lines::accept);
                }
            }
            if (cited == null) {
                return Optional.empty();
            }
            String name = root.relativize(cited).toString().replace('\\', '/');
            return Optional.of(new Citation(name, lines.getMin(), lines.getMax()));
        } catch (IOException | RuntimeException | IOError e) {
            return Optional.empty();
        }
    }

    // The path

    /**
     * What the path text may stand for: the text itself and each of its tails after a space, as written and trimmed,
     * then each of those without quotes and without a surrounding pair of brackets.
     */
    private static Set<String> spellings(String pathText) {
        Set<String> spellings = new LinkedHashSet<>();
        IntStream.rangeClosed(0, pathText.length())
                .filter(from -> from == 0 || isSpace(pathText.charAt(from - 1)))
                .mapToObj(pathText::substring)
                .forEach(tail -> add(spellings, tail));
        unquote(spellings, List.copyOf(spellings));
        Set<String> unbracketed = new LinkedHashSet<>();
        spellings.forEach(spelling -> add(unbracketed, unbracketed(spelling)));
        unbracketed.removeAll(spellings);
        spellings.addAll(unbracketed);
        // Quotes inside brackets show only once the brackets are gone.
        unquote(spellings, List.copyOf(unbracketed));
        return spellings;
    }

    private static void add(Set<String> spellings, String text) {
        for (String spelling : List.of(text, trimmed(text))) {
            if (!spelling.isEmpty()) {
                spellings.add(spelling);
            }
        }
    }

    /** Takes the quotes off one layer at a time, keeping every step: any of them may be part of the name. */
    private static void unquote(Set<String> spellings, List<String> quoted) {
        Set<String> layer = new LinkedHashSet<>(quoted);
        for (int i = 0; i < MAX_QUOTE_LAYERS; i++) {
            Set<String> next = new LinkedHashSet<>();
            layer.forEach(text -> add(next, unquoted(text)));
            next.removeAll(spellings);
            spellings.addAll(next);
            layer = next;
        }
    }

    /** One quote less at each end that has one: the closing one may stand after the line number. */
    private static String unquoted(String text) {
        int from = !text.isEmpty() && isQuote(text.charAt(0)) ? 1 : 0;
        int to = text.length() > from && isQuote(text.charAt(text.length() - 1)) ? text.length() - 1 : text.length();
        return text.substring(from, to);
    }

    /** One opening bracket less, and its closing one when the text has it: it may stand after the line. */
    private static String unbracketed(String text) {
        if (!text.startsWith("[") && !text.startsWith("(")) {
            return text;
        }
        String closing = text.startsWith("[") ? "]" : ")";
        return text.substring(1, text.endsWith(closing) ? text.length() - 1 : text.length());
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
     * none, when a symbolic link or a parent segment is on the way, or when it is git's own data. A parent segment
     * would be taken away before the link ahead of it is seen.
     */
    private static Path fileAt(String spelling, Path root, Path given) throws IOException {
        Path path;
        try {
            path = Path.of(spelling.replace('\\', '/'));
        } catch (InvalidPathException e) {
            return null;
        }
        if (IntStream.range(0, path.getNameCount()).anyMatch(i -> path.getName(i).toString().equals(".."))) {
            return null;
        }
        Path relative = path;
        if (path.isAbsolute()) {
            Path absolute = path.normalize();
            Path base = absolute.startsWith(root) ? root : given;
            if (!absolute.startsWith(base)) {
                return null;
            }
            relative = base.relativize(absolute);
        }
        Path file = root.resolve(relative).normalize();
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
        return real.startsWith(root) && !isGitData(root.relativize(real)) ? real : null;
    }

    private static boolean isGitData(Path file) {
        return IntStream.range(0, file.getNameCount())
                .anyMatch(i -> file.getName(i).toString().equalsIgnoreCase(".git"));
    }

    // The lines

    /**
     * Every number after the path widens the range, whatever separates them, so that no way of writing several lines
     * has to be known. Grouped digits count both apart and together. The first run is the cited line.
     */
    private static List<Integer> numbers(String rest) {
        return Stream.concat(
                        NUMBER.matcher(rest).results().map(MatchResult::group),
                        GROUPED_NUMBER.matcher(rest).results()
                                .map(match -> match.group().codePoints()
                                        .filter(Character::isDigit)
                                        .collect(StringBuilder::new, StringBuilder::appendCodePoint,
                                                StringBuilder::append)
                                        .toString()))
                .map(SecretCitations::value)
                .toList();
    }

    /** Whether the cited line can be in the file; the lines of a large one are not counted. */
    private static boolean hasLine(Path file, int line, Map<Path, Integer> lineCounts) throws IOException {
        if (line < 1) {
            return false;
        }
        Integer count = lineCounts.get(file);
        if (count == null) {
            count = Files.size(file) > MAX_COUNTED_BYTES ? Integer.MAX_VALUE : lineCount(file);
            lineCounts.put(file, count);
        }
        return line <= count;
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
