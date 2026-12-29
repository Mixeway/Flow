package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The single place that keeps secret values away from the LLM: every outgoing text goes through
 * {@link #redact}, every search pattern coming back from the model through {@link #reveal}.
 * In raw mode, meant for a locally hosted model, outgoing text is not masked.
 * <p>
 * The values leave this object only through {@link #reveal}. File content is repository-controlled,
 * so the PEM rules work segment by segment with bounded expressions.
 */
public final class SecretRedactor {

    public static final String SECRET = "«SECRET»";
    public static final String OTHER_SECRET = "«OTHER_SECRET»";

    /** Shorter lines of a multi-line value are too common in ordinary text to be masked on their own. */
    private static final int MIN_LINE_VALUE_LENGTH = 8;

    private static final Pattern PEM_HEADER = Pattern.compile("-----(BEGIN|END) [A-Z0-9 ]{1,64}-----");
    /** A line break, either real or written out as the two characters of an escape in a one-line string. */
    private static final Pattern LINE_BREAK = Pattern.compile("[\\n\\r]|\\\\[nr]");
    /**
     * Indentation and the line number of a file excerpt ({@code 12| }, {@code 12: }) or the
     * {@code path:12: } of a search result, whose path may contain spaces.
     */
    private static final Pattern LINE_PREFIX =
            Pattern.compile("[ \\t]*(?:\\d{1,9}[:|][ \\t]?|[^:\\n]{1,200}:\\d{1,9}: )?");
    /** What starts a commented-out line. {@code //} counts only when set apart, as base64 may begin with it. */
    private static final Pattern COMMENT_MARKER = Pattern.compile("#|/\\*|\\*|<!--|--|;|%|>|//(?![^\\s\"'`])");
    /** Base64, possibly in several pieces: a key written on one line may use spaces for its line breaks. */
    private static final Pattern KEY_MATERIAL = Pattern.compile("[A-Za-z0-9+/=][A-Za-z0-9+/= \\t]*+");
    private static final Pattern ARMOR_HEADER = Pattern.compile("[A-Za-z0-9-]{1,64}:(?:[ \\t].*)?");
    /** Appended by the code search tools to a line they clip. */
    private static final String TRUNCATION_MARK = "…(truncated)";
    /** Shorter beginnings of a value before the truncation mark are too common in ordinary text. */
    private static final int MIN_CLIPPED_LENGTH = 4;
    /** The length the code search tools clip a line to, so nothing longer stands before the mark. */
    private static final int MAX_CLIPPED_LENGTH = 400;
    /** A base64 piece this long followed by a semicolon is taken for key material, not for a statement. */
    private static final int MIN_TERMINATED_KEY_LENGTH = 16;

    private final String secret;
    /** Longest first, so that no value hides the rest of a longer one; the group's value wins a tie. */
    private final List<Value> values;
    private final boolean sendRawValue;

    public SecretRedactor(String secret, Collection<String> otherSecrets, boolean sendRawValue) {
        this.secret = isBlank(secret) ? null : secret;
        this.sendRawValue = sendRawValue;
        List<Value> collected = new ArrayList<>();
        addValue(collected, this.secret, SECRET);
        otherSecrets.forEach(other -> addValue(collected, other, OTHER_SECRET));
        collected.sort(Comparator.comparingInt((Value value) -> value.text().length()).reversed());
        this.values = List.copyOf(collected);
    }

    /** Masks the content of PEM blocks and every known value; to be applied to any text sent to the LLM. */
    public String redact(String text) {
        if (sendRawValue || text == null || text.isEmpty()) {
            return text;
        }
        // All ranges are found in the original text, so a marker is never searched for values.
        Mask mask = new Mask(text.length());
        BitSet frame = maskPemBlocks(text, mask);
        maskValues(text, mask, frame);
        maskClippedValues(text, mask, frame);
        return mask.apply(text);
    }

    /** Whether the text holds a known value in any letter case; always false in raw mode, where nothing is masked. */
    public boolean holdsValueIgnoringCase(String text) {
        if (sendRawValue || text == null) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return values.stream().anyMatch(value -> lower.contains(value.text().toLowerCase(Locale.ROOT)));
    }

    /** Puts the value back into a search pattern of the model, as a literal. */
    public String reveal(String searchPattern) {
        if (secret == null || searchPattern == null) {
            return searchPattern;
        }
        return searchPattern.replace(SECRET, Pattern.quote(secret));
    }

    /** A value spanning several lines is also known line by line: an excerpt may hold only some of them. */
    private static void addValue(List<Value> values, String text, String marker) {
        if (isBlank(text)) {
            return;
        }
        boolean multiLine = LINE_BREAK.matcher(text).find();
        values.add(new Value(text, marker, multiLine && PEM_HEADER.matcher(text).find()));
        if (multiLine) {
            LINE_BREAK.splitAsStream(text)
                    .map(line -> withoutTrailingBackslashes(line.trim()))
                    .filter(line -> line.length() >= MIN_LINE_VALUE_LENGTH && !PEM_HEADER.matcher(line).matches())
                    .forEach(line -> values.add(new Value(line, marker, false)));
        }
    }

    /** What a break escaped twice, as in JSON inside JSON, leaves at the end of a line. */
    private static String withoutTrailingBackslashes(String line) {
        int end = line.length();
        while (end > 0 && line.charAt(end - 1) == '\\') {
            end--;
        }
        return line.substring(0, end);
    }

    /**
     * A block keeps its headers and loses what is between them. A header without its counterpart,
     * as at the edge of an excerpt, takes the neighbouring run of key material with it.
     *
     * @return the positions of the PEM headers and of all line breaks, which frame the blocks
     */
    private BitSet maskPemBlocks(String text, Mask mask) {
        List<Header> found = new ArrayList<>();
        BitSet positions = new BitSet();
        Matcher matcher = PEM_HEADER.matcher(text);
        while (matcher.find()) {
            found.add(new Header("BEGIN".equals(matcher.group(1)), matcher.start(), matcher.end()));
            positions.set(matcher.start(), matcher.end());
        }
        for (int at = text.indexOf('\n'); at >= 0; at = text.indexOf('\n', at + 1)) {
            positions.set(at);
        }
        for (int i = 0; i < found.size(); i++) {
            Header header = found.get(i);
            if (header.begin()) {
                Header next = i + 1 < found.size() ? found.get(i + 1) : null;
                if (next != null && !next.begin()) {
                    maskBlockBody(text, header, next, mask);
                    i++;
                } else {
                    maskRun(text, header.end(), next == null ? text.length() : next.start(), true, mask);
                }
            } else {
                maskRun(text, i == 0 ? 0 : found.get(i - 1).end(), header.start(), false, mask);
            }
        }
        return positions;
    }

    private void maskBlockBody(String text, Header begin, Header end, Mask mask) {
        List<Segment> segments = segments(text, begin.end(), end.start());
        if (segments.stream().allMatch(segment -> segment.content().isEmpty())) {
            return;
        }
        String firstKeyLine = segments.stream()
                .map(Segment::content)
                .filter(content -> KEY_MATERIAL.matcher(content).matches())
                .findFirst()
                .orElse(null);
        // Everything between the headers: a narrower range can leave out body that shares a header's line.
        mask.add(begin.end(), end.start(), markerFor(text.substring(begin.start(), end.end()), firstKeyLine));
    }

    /** Masks the key material that follows a lone BEGIN header, or precedes a lone END header. */
    private void maskRun(String text, int from, int to, boolean forward, Mask mask) {
        List<Segment> segments = segments(text, from, to);
        if (!forward) {
            Collections.reverse(segments);
        }
        int runStart = to;
        int runEnd = from;
        String firstKeyLine = null;
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            String content = segment.content();
            if (content.isEmpty()) {
                // A blank line, or only punctuation, as between concatenated strings.
                continue;
            }
            if (KEY_MATERIAL.matcher(content).matches()) {
                runStart = Math.min(runStart, segment.start());
                runEnd = Math.max(runEnd, segment.end());
                if (firstKeyLine == null || !forward) {
                    firstKeyLine = content;
                }
            } else if (forward && firstKeyLine == null && ARMOR_HEADER.matcher(content).matches()) {
                // Armor headers stand between a BEGIN header and the body. On the header's own line the
                // body may follow them, so that line is masked from the header's end.
                runStart = Math.min(runStart, i == 0 ? from : segment.start());
                runEnd = Math.max(runEnd, segment.end());
            } else {
                break;
            }
        }
        if (runStart < runEnd) {
            // A key on one line is recognised by its first piece: its value may have real line breaks.
            String firstPiece = firstKeyLine == null ? null : firstKeyLine.split("[ \\t]", 2)[0];
            mask.add(runStart, runEnd, markerFor(text.substring(runStart, runEnd), firstPiece));
        }
    }

    private String markerFor(String block, String firstKeyLine) {
        boolean ofTheGroup = secret != null
                && (block.contains(secret) || (firstKeyLine != null && secret.contains(firstKeyLine)));
        return ofTheGroup ? SECRET : OTHER_SECRET;
    }

    private static List<Segment> segments(String text, int from, int to) {
        List<Segment> segments = new ArrayList<>();
        Matcher breaks = LINE_BREAK.matcher(text).region(from, to);
        int start = from;
        while (breaks.find()) {
            segments.add(segment(text, start, breaks.start()));
            start = breaks.end();
        }
        segments.add(segment(text, start, to));
        return segments;
    }

    /** Narrows a piece of a line to its content, without the line number and string literal punctuation. */
    private static Segment segment(String text, int from, int to) {
        Matcher prefix = LINE_PREFIX.matcher(text).region(from, to);
        int start = prefix.lookingAt() ? prefix.end() : from;
        int end = trimEnd(text, start, to);
        if (text.substring(start, end).endsWith(TRUNCATION_MARK)) {
            end = trimEnd(text, start, end - TRUNCATION_MARK.length());
        }
        start = skipLeading(text, start, end);
        return new Segment(start, end, text.substring(start, end));
    }

    /** Skips comment markers, quotes and concatenation punctuation at the start of a line. */
    private static int skipLeading(String text, int start, int end) {
        Matcher comment = COMMENT_MARKER.matcher(text).region(start, end);
        int at = start;
        while (at < end) {
            if (comment.region(at, end).lookingAt()) {
                at = comment.end();
            } else if (isLeadingPunctuation(text, at, end)) {
                at++;
            } else {
                break;
            }
        }
        return at;
    }

    /** A quote or comma, or the plus sign and spaces that start a continued string concatenation. */
    private static boolean isLeadingPunctuation(String text, int at, int end) {
        char first = text.charAt(at);
        boolean concatenation = first == '+' && at + 1 < end && " \"'".indexOf(text.charAt(at + 1)) >= 0;
        return concatenation || "\"'`,".indexOf(first) >= 0 || Character.isWhitespace(first);
    }

    private static int trimEnd(String text, int start, int end) {
        while (end > start) {
            char last = text.charAt(end - 1);
            char before = end - 1 > start ? text.charAt(end - 2) : 0;
            boolean concatenation = last == '+' && " \"'".indexOf(before) >= 0;
            // A semicolon ending a statement keeps a line of code from looking like a key.
            boolean terminator = last == ';' && ("\"'`".indexOf(before) >= 0 || endsInLongKeyPiece(text, start, end - 1));
            if (!concatenation && !terminator && !Character.isWhitespace(last) && "\"'`,\\".indexOf(last) < 0) {
                break;
            }
            end--;
        }
        return end;
    }

    private static boolean endsInLongKeyPiece(String text, int start, int end) {
        int from = end - MIN_TERMINATED_KEY_LENGTH;
        if (from < start) {
            return false;
        }
        for (int i = from; i < end; i++) {
            char c = text.charAt(i);
            if (!(c < 128 && Character.isLetterOrDigit(c)) && "+/=".indexOf(c) < 0) {
                return false;
            }
        }
        return true;
    }

    private void maskValues(String text, Mask mask, BitSet frame) {
        for (Value value : values) {
            // A whole key matched as one value must not take the headers of its block with it.
            BitSet kept = value.pemBlock() ? frame : new BitSet();
            int claimedTo = 0;
            int claim = 0;
            for (int at = text.indexOf(value.text()); at >= 0; at = text.indexOf(value.text(), at + 1)) {
                if (claim == 0 || at >= claimedTo) {
                    claim = mask.newClaim(value.marker());
                }
                int end = at + value.text().length();
                mask.claim(claim, Math.max(at, claimedTo), end, kept);
                claimedTo = end;
            }
        }
    }

    /** A clipped line may end in the middle of a value, which then matches only by its beginning. */
    private void maskClippedValues(String text, Mask mask, BitSet frame) {
        for (int mark = text.indexOf(TRUNCATION_MARK); mark >= 0; mark = text.indexOf(TRUNCATION_MARK, mark + 1)) {
            int end = mark > 0 && text.charAt(mark - 1) == ' ' ? mark - 1 : mark;
            Value clipped = null;
            int length = 0;
            for (Value value : values) {
                int found = clippedLength(text, end, value.text());
                if (found > length || (found > 0 && found == length && SECRET.equals(value.marker()))) {
                    clipped = value;
                    length = found;
                }
            }
            if (clipped != null) {
                BitSet kept = clipped.pemBlock() ? frame : new BitSet();
                mask.claim(mask.newClaim(clipped.marker()), end - length, end, kept);
            }
        }
    }

    /** The length of the longest text ending at {@code end} that the value starts with, or 0. */
    private static int clippedLength(String text, int end, String value) {
        int longest = Math.min(Math.min(value.length(), MAX_CLIPPED_LENGTH), end);
        for (int length = longest; length >= MIN_CLIPPED_LENGTH; length--) {
            if (text.regionMatches(end - length, value, 0, length)) {
                return length;
            }
        }
        return 0;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** Which characters of a text are replaced by which marker. The first claim on a character stands. */
    private static final class Mask {
        private final int[] owners;
        private final List<String> markers = new ArrayList<>();

        private Mask(int length) {
            owners = new int[length];
        }

        private int newClaim(String marker) {
            markers.add(marker);
            return markers.size();
        }

        private void add(int from, int to, String marker) {
            claim(newClaim(marker), from, to, new BitSet());
        }

        private void claim(int claim, int from, int to, BitSet kept) {
            for (int i = from; i < to; i++) {
                if (owners[i] == 0 && !kept.get(i)) {
                    owners[i] = claim;
                }
            }
        }

        private String apply(String text) {
            StringBuilder out = new StringBuilder(text.length());
            for (int i = 0; i < owners.length; i++) {
                if (owners[i] == 0) {
                    out.append(text.charAt(i));
                } else if (i == 0 || owners[i] != owners[i - 1]) {
                    out.append(markers.get(owners[i] - 1));
                }
            }
            return out.toString();
        }
    }

    /** @param pemBlock whether the value is a multi-line one with PEM headers */
    private record Value(String text, String marker, boolean pemBlock) {
    }

    private record Header(boolean begin, int start, int end) {
    }

    private record Segment(int start, int end, String content) {
    }
}
