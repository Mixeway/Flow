package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What one group's conversation may show of the scan. Known values are masked by the {@link SecretRedactor}; the line
 * of a candidate whose value is not known cannot be, so it is withheld wherever lines of its file are shown.
 */
final class SecretMask {

    /** Stands for a line that holds a secret whose value is not known. */
    static final String WITHHELD = "«LINE WITHHELD»";

    private static final Pattern PEM_HEADER = Pattern.compile("-----(?:BEGIN|END) [A-Z0-9 ]{1,64}-----");
    /**
     * Stands for a withheld line while the values are masked. It reads as key material, so that the line does not end
     * the run of a key the redactor is following.
     */
    private static final String STAND_IN = "LINEWITHHELD";

    /**
     * The lines withheld in a scan, by file as {@link #canonical} names it. Of a whole file every line is withheld:
     * it holds a secret of which nothing is known, not even where it stands now.
     */
    record WithheldLines(Path root, Map<String, Set<Integer>> byFile, Set<String> wholeFiles) {

        static final WithheldLines NONE = new WithheldLines(null, Map.of(), Set.of());

        /** @param unreadable the candidates whose reported line could not be read */
        static WithheldLines of(List<SecretCandidate> candidates, Collection<SecretCandidate> unreadable, String repoDir) {
            Path root;
            try {
                root = Path.of(repoDir).toRealPath();
            } catch (IOException | RuntimeException e) {
                return NONE;
            }
            Map<String, Set<Integer>> byFile = new HashMap<>();
            for (SecretCandidate candidate : candidates) {
                String file = hasText(candidate.secret()) ? null : canonical(root, candidate.file());
                if (file != null) {
                    byFile.computeIfAbsent(file, name -> new TreeSet<>()).add(candidate.line());
                }
            }
            Set<String> wholeFiles = unreadable.stream()
                    .map(candidate -> canonical(root, candidate.file()))
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            return new WithheldLines(root, byFile, wholeFiles);
        }

        /** What the withheld lines of the file start with when each is numbered as {@code 12| text}. */
        private List<Pattern> inFile(String file) {
            String name = byFile.isEmpty() ? null : canonical(root, file);
            return name == null ? List.of() : starts(name, "", "| ");
        }

        /** What the withheld lines start with in the {@code path:12: text} results of a search. */
        private List<Pattern> inHits() {
            return byFile.keySet().stream()
                    .flatMap(name -> starts(name, name + ":", ": ").stream())
                    .toList();
        }

        private List<Pattern> starts(String name, String before, String after) {
            Stream<String> numbers = wholeFiles.contains(name)
                    ? Stream.of("\\d+")
                    : byFile.getOrDefault(name, Set.of()).stream().map(String::valueOf);
            return numbers
                    .map(number -> Pattern.compile("(?<![^\\n])" + Pattern.quote(before) + number + Pattern.quote(after)))
                    .toList();
        }

        /** One name per file of the checkout, whatever spelling, link or letter case leads to it. */
        private static String canonical(Path root, String file) {
            if (file == null) {
                return null;
            }
            try {
                Path path = root.resolve(file).normalize();
                Path named = Files.exists(path) ? path.toRealPath() : path;
                return named.startsWith(root) ? root.relativize(named).toString().replace('\\', '/') : null;
            } catch (IOException | InvalidPathException e) {
                return null;
            }
        }
    }

    private final SecretRedactor redactor;
    /** Masks in raw mode too: what is stored never holds a value. */
    private final SecretRedactor storageRedactor;
    private final WithheldLines withheld;

    SecretMask(SecretRedactor redactor) {
        this(redactor, redactor, WithheldLines.NONE);
    }

    private SecretMask(SecretRedactor redactor, SecretRedactor storageRedactor, WithheldLines withheld) {
        this.redactor = redactor;
        this.storageRedactor = storageRedactor;
        this.withheld = withheld;
    }

    /**
     * The mask of a group, which hides the values of all candidates of the scan and the hidden texts. Those are never
     * the group's own value, so that they cannot be revealed in a search pattern.
     */
    static SecretMask of(SecretGroup group, List<SecretCandidate> scan, List<String> hiddenTexts,
                         WithheldLines withheld, boolean sendRawValue) {
        String own = knownText(group.candidates().get(0));
        List<String> others = Stream.concat(scan.stream().map(SecretMask::knownText), hiddenTexts.stream())
                .filter(Objects::nonNull)
                .filter(text -> !text.equals(own))
                .distinct()
                .toList();
        SecretRedactor masking = new SecretRedactor(own, others, false);
        return sendRawValue
                ? new SecretMask(new SecretRedactor(own, others, true), masking, WithheldLines.NONE)
                : new SecretMask(masking, masking, withheld);
    }

    /** The value, or the matched text that stands in for a value the scanner did not give. */
    static String knownText(SecretCandidate candidate) {
        if (hasText(candidate.secret())) {
            return candidate.secret();
        }
        return hasText(candidate.match()) ? candidate.match() : null;
    }

    String redact(String text) {
        return redactor.redact(text);
    }

    /** Whether the text holds a known value in any letter case, for text that was changed before it could be masked. */
    boolean holdsValueIgnoringCase(String text) {
        return redactor.holdsValueIgnoringCase(text);
    }

    String redactForStorage(String text) {
        return storageRedactor.redact(text);
    }

    String reveal(String searchPattern) {
        return redactor.reveal(searchPattern);
    }

    /** Masks lines of one file, each numbered as {@code 12| text}. */
    String redactLines(String file, String numberedLines) {
        return redactWithholding(numberedLines, withheld.inFile(file));
    }

    /** Masks the {@code path:12: text} results of a search. */
    String redactHits(String hits) {
        return redactWithholding(hits, withheld.inHits());
    }

    /**
     * The lines are taken out before the values are masked, since a masked key may swallow the number of the line
     * after it. Their PEM headers stay until then, as the key on the neighbouring lines is found by them.
     */
    private String redactWithholding(String text, List<Pattern> starts) {
        String result = text;
        for (Pattern start : starts) {
            result = replaceLines(result, start, true);
        }
        result = redactor.redact(result);
        for (Pattern start : starts) {
            result = replaceLines(result, start, false);
        }
        return result;
    }

    /** Replaces what follows the start on each line that has it. */
    private static String replaceLines(String text, Pattern start, boolean keepPemHeaders) {
        StringBuilder out = new StringBuilder();
        int copied = 0;
        Matcher line = start.matcher(text);
        while (line.find()) {
            int from = line.end();
            int to = text.indexOf('\n', from);
            to = to < 0 ? text.length() : to;
            out.append(text, copied, from)
                    .append(keepPemHeaders ? standIn(text.substring(from, to)) : WITHHELD);
            copied = to;
        }
        return out.append(text, copied, text.length()).toString();
    }

    private static String standIn(String line) {
        String headers = PEM_HEADER.matcher(line).results().map(MatchResult::group).collect(Collectors.joining());
        return headers.isEmpty() ? STAND_IN : headers;
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }
}
