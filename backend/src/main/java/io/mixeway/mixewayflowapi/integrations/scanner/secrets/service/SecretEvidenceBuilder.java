package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretCandidate;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PathClass;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.PemType;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Place;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.service.SecretEvidence.Variant;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.io.IOError;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Collects the {@link SecretEvidence} of a secret from its value, the scanner's candidates and the checkout.
 * It calls nothing outside the machine and logs neither values nor file content. Text that is changed on its way into
 * the evidence (lower-cased, decoded, cut) is masked before that, as the changed form of a value is not recognised.
 */
@Component
@Log4j2
public class SecretEvidenceBuilder {

    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final int HOST_WINDOW_LINES = 5;
    private static final int MAX_HOSTS = 10;
    /** Longer lines are generated or hostile content; nothing is read from them. */
    private static final int MAX_LINE_CHARS = 2000;
    private static final int MAX_JWT_FIELDS = 20;
    private static final int MAX_JWT_TEXT = 100;
    /** The first character of every marker that stands for a masked value. */
    private static final char MARKER_START = SecretRedactor.SECRET.charAt(0);
    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{C}\\p{Zl}\\p{Zp}]");

    private static final Pattern UUID = Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");
    private static final Pattern HEX = Pattern.compile("\\p{XDigit}+");
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");
    private static final Pattern JWT = Pattern.compile("([A-Za-z0-9_-]+)\\.([A-Za-z0-9_-]+)\\.[A-Za-z0-9_-]*");
    private static final Pattern PEM_HEADER = Pattern.compile("-----BEGIN ([A-Z0-9 ]{1,64})-----");
    private static final Pattern ANGLE_BRACKETS = Pattern.compile("<[^<>]*>");
    private static final Pattern VARIABLE_REFERENCE = Pattern.compile("\\$\\{[^}]*}");
    private static final List<String> PLACEHOLDER_WORDS =
            List.of("example", "dummy", "changeme", "fake", "sample", "xxx");

    /** Where a path splits into words: punctuation, camelCase and the border of letters and digits. */
    private static final Pattern PATH_TOKEN_BOUNDARY = Pattern.compile(
            "[^\\p{L}\\p{N}]+|(?<=\\p{Ll})(?=\\p{Lu})|(?<=\\p{L})(?=\\p{N})|(?<=\\p{N})(?=\\p{L})");
    private static final Set<String> FIXTURE_TOKENS = Set.of("fixture", "fixtures", "testdata");
    private static final Set<String> MOCK_TOKENS = Set.of("mock", "mocks", "stub", "stubs");
    private static final Set<String> TEST_TOKENS = Set.of("test", "tests");
    private static final Set<String> EXAMPLE_TOKENS = Set.of("example", "examples", "sample", "samples");
    /* Words that production code uses too (KeySpec, EmailTemplate, openapi-spec) count only when they stand alone. */
    private static final Set<String> SPEC_WORDS = Set.of("spec", "specs");
    private static final Set<String> DEMO_DIRECTORIES = Set.of("demo", "demos");
    private static final Set<String> EXAMPLE_NAME_PARTS =
            Set.of("example", "examples", "sample", "samples", "template", "templates", "demo", "demos");
    private static final List<String> DOC_EXTENSIONS = List.of(".md", ".rst", ".adoc");
    private static final List<String> CONFIG_EXTENSIONS =
            List.of(".yml", ".yaml", ".properties", ".json", ".toml", ".ini", ".conf", ".xml");

    private static final Set<String> PROFILE_SEGMENTS =
            Set.of("dev", "test", "staging", "stage", "qa", "uat", "prod", "production", "local");
    private static final Pattern APPLICATION_PROFILE = Pattern.compile("application-([^.]+)\\..+");
    private static final Pattern ENV_PROFILE = Pattern.compile("\\.env\\.([^.]+).*");

    /** An identifier followed by an assignment; a colon before "//" is a URL scheme, not an assignment. */
    private static final Pattern ASSIGNMENT =
            Pattern.compile("([A-Za-z_][A-Za-z0-9_.\\-]{0,99})[\"'\\]]{0,4}\\s{0,20}(?::=|=>|=|:(?!//))");
    private static final List<String> COMMENT_STARTS = List.of("#", "//", "*", "--", "<!--");

    /** A URL's authority (group 1), a bare localhost or a bare IPv4 address. */
    private static final Pattern HOST_MENTION = Pattern.compile(
            "(?i)\\b[a-z][a-z0-9+.\\-]{0,29}://([^\\s/?#\"'`<>\\\\,;()]*)"
                    + "|(?<![\\w.\\-])localhost(?![\\w\\-]|\\.\\w)"
                    + "|(?<![\\w.])(?:(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?!\\w|\\.\\d)");
    /** Where a URL's authority ends. */
    private static final Pattern URL_PATH = Pattern.compile("[/?#]");
    private static final Pattern HOST_AND_PORT =
            Pattern.compile("(\\[[0-9a-fA-F:.]+]|[A-Za-z0-9._\\-]+)(?::(?:\\d*|\\$.*))?");

    private final SecretTokenFormats tokenFormats;
    private final ObjectMapper json = new ObjectMapper();

    public SecretEvidenceBuilder(SecretTokenFormats tokenFormats) {
        this.tokenFormats = tokenFormats;
    }

    /** What the checkout says about a value: the files that hold it and the hosts written around it. */
    private record Head(int inTests, int elsewhere, Set<String> hosts) {
        static Head empty() {
            return new Head(0, 0, new LinkedHashSet<>());
        }
    }

    /** The evidence of a group whose scan reported nothing else. */
    SecretEvidence build(SecretGroup group, String repoDir) {
        return build(group, repoDir,
                SecretMask.of(group, group.candidates(), List.of(), SecretMask.WithheldLines.NONE, false));
    }

    /** @param mask what may be shown of the values of the group's scan */
    SecretEvidence build(SecretGroup group, String repoDir, SecretMask mask) {
        String value = group.secret() == null || group.secret().isEmpty() ? null : group.secret();
        Path root = checkoutRoot(repoDir);
        SecretTokenFormats.Format format = value == null
                ? null
                : tokenFormats.formatOf(value).orElse(null);
        Path checkout = absolute(repoDir);
        List<Place> places = group.candidates().stream()
                .map(candidate -> placeOf(candidate, value, root, checkout, mask))
                .toList();
        Head head = value == null || root == null ? Head.empty() : searchHead(root, value, group.candidates(), mask);
        boolean inHead = value == null
                ? !group.candidates().isEmpty() && fileInCheckout(root, relativePath(group.candidates().get(0).file(), root, checkout)) != null
                : head.inTests() + head.elsewhere() > 0;

        return new SecretEvidence(
                value == null ? 0 : value.length(),
                value == null ? 0 : entropy(value),
                value == null ? "other" : shape(value, mask),
                value != null && isPlaceholder(value, format),
                value != null && tokenFormats.isKnownExample(value),
                format == null ? null : format.provider(),
                format == null ? Variant.NONE : format.variant(),
                pemType(value, group.candidates()),
                isSshPublicKey(value, group.candidates()),
                value == null ? null : jwtSummary(value, mask),
                places,
                head.inTests(), head.elsewhere(),
                List.copyOf(head.hosts()), inHead);
    }

    // The value itself

    /** Shannon entropy in bits per character. */
    private static double entropy(String value) {
        double length = value.codePointCount(0, value.length());
        return value.codePoints().boxed()
                .collect(Collectors.groupingBy(c -> c, Collectors.counting()))
                .values().stream()
                .mapToDouble(count -> -(count / length) * (Math.log(count / length) / Math.log(2)))
                .sum();
    }

    private String shape(String value, SecretMask mask) {
        if (value.contains("-----BEGIN")) {
            return "pem";
        }
        if (UUID.matcher(value).matches()) {
            return "uuid";
        }
        if (HEX.matcher(value).matches() && (value.length() == 32 || value.length() == 40 || value.length() == 64)) {
            return "hex" + value.length();
        }
        if (jwtSummary(value, mask) != null) {
            return "jwt";
        }
        if (value.length() >= 16 && value.length() % 4 == 0 && BASE64.matcher(value).matches()) {
            return "base64";
        }
        return "other";
    }

    /**
     * Values that are written to be replaced. In a live provider format the whole rest after the prefix has to be a
     * placeholder: a key's random part may well contain one of the words.
     */
    private static boolean isPlaceholder(String value, SecretTokenFormats.Format format) {
        if (format != null && format.variant() == Variant.LIVE) {
            String rest = value.substring(format.prefix().length());
            return !rest.isEmpty()
                    && (PLACEHOLDER_WORDS.contains(rest.toLowerCase(Locale.ROOT)) || hasPlaceholderShape(rest));
        }
        String lower = value.toLowerCase(Locale.ROOT);
        return PLACEHOLDER_WORDS.stream().anyMatch(lower::contains) || hasPlaceholderShape(value);
    }

    private static boolean hasPlaceholderShape(String value) {
        String lower = value.toLowerCase(Locale.ROOT);
        return ANGLE_BRACKETS.matcher(value).matches()
                || VARIABLE_REFERENCE.matcher(value).matches()
                || lower.chars().distinct().count() == 1
                || isSequence(lower);
    }

    /** Consecutive characters, such as abcdef or 1234567890. */
    private static boolean isSequence(String value) {
        for (int i = 1; i < value.length(); i++) {
            char previous = value.charAt(i - 1);
            char current = value.charAt(i);
            if (current != previous + 1 && !(previous == '9' && current == '0')) {
                return false;
            }
        }
        return true;
    }

    /**
     * The kind of key the PEM headers announce, in the value and in every candidate's matched text. The most
     * sensitive one counts, since a public key may be dismissed without asking anyone.
     */
    private static PemType pemType(String value, List<SecretCandidate> candidates) {
        List<PemType> types = new ArrayList<>();
        Stream.concat(Stream.of(value), candidates.stream().map(SecretCandidate::match))
                .filter(Objects::nonNull)
                .forEach(text -> addPemTypes(text, types));
        return Stream.of(PemType.PRIVATE_KEY, PemType.ENCRYPTED_PRIVATE_KEY, PemType.CERTIFICATE, PemType.PUBLIC_KEY)
                .filter(types::contains)
                .findFirst()
                .orElse(PemType.NONE);
    }

    private static void addPemTypes(String text, List<PemType> types) {
        Matcher header = PEM_HEADER.matcher(text);
        boolean found = header.find();
        while (found) {
            String label = header.group(1);
            int start = header.end();
            found = header.find();
            String body = text.substring(start, found ? header.start() : text.length());
            if (label.contains("PRIVATE KEY")) {
                types.add(label.contains("ENCRYPTED") || body.contains("Proc-Type: 4,ENCRYPTED")
                        ? PemType.ENCRYPTED_PRIVATE_KEY : PemType.PRIVATE_KEY);
            } else if (label.contains("CERTIFICATE")) {
                types.add(PemType.CERTIFICATE);
            } else if (label.contains("PUBLIC KEY")) {
                types.add(PemType.PUBLIC_KEY);
            }
        }
    }

    private static boolean isSshPublicKey(String value, List<SecretCandidate> candidates) {
        return Stream.concat(Stream.of(value), candidates.stream().map(SecretCandidate::match))
                .filter(Objects::nonNull)
                .map(String::strip)
                .anyMatch(text -> text.startsWith("ssh-rsa ") || text.startsWith("ssh-ed25519 ")
                        || text.startsWith("ecdsa-sha2-"));
    }

    /** The algorithm, the type and the payload's field names; of the values only the issuer and the expiry. */
    private String jwtSummary(String value, SecretMask mask) {
        Matcher token = JWT.matcher(value);
        if (!token.matches()) {
            return null;
        }
        JsonNode header = decode(token.group(1));
        JsonNode payload = decode(token.group(2));
        if (header == null || payload == null || !header.has("alg")) {
            return null;
        }
        List<String> fields = new ArrayList<>();
        payload.fieldNames().forEachRemaining(field -> {
            if (fields.size() < MAX_JWT_FIELDS) {
                fields.add(bounded(field, mask));
            }
        });
        StringBuilder summary = new StringBuilder("alg=").append(bounded(header.path("alg").asText(), mask));
        if (header.has("typ")) {
            summary.append(", typ=").append(bounded(header.path("typ").asText(), mask));
        }
        summary.append(", fields=").append(fields);
        for (String claim : List.of("iss", "exp")) {
            if (payload.path(claim).isValueNode()) {
                summary.append(", ").append(claim).append('=').append(bounded(payload.path(claim).asText(), mask));
            }
        }
        return summary.toString();
    }

    /** Text the repository's author controls, made short and kept on one line. Cutting it could leave a part of a value. */
    private static String bounded(String text, SecretMask mask) {
        String printable = mask.redact(UNPRINTABLE.matcher(mask.redact(text)).replaceAll(""));
        return printable.length() <= MAX_JWT_TEXT ? printable : printable.substring(0, MAX_JWT_TEXT);
    }

    /** The JSON object a Base64url segment holds, or null when it holds none. */
    private JsonNode decode(String segment) {
        try {
            JsonNode node = json.readTree(new String(Base64.getUrlDecoder().decode(segment), StandardCharsets.UTF_8));
            return node != null && node.isObject() ? node : null;
        } catch (IllegalArgumentException | JsonProcessingException e) {
            return null;
        }
    }

    // The places the scanner reported

    private Place placeOf(SecretCandidate candidate, String value, Path root, Path checkout, SecretMask mask) {
        String relative = relativePath(candidate.file(), root, checkout);
        return new Place(relative == null ? candidate.file() : relative,
                candidate.line(), candidate.commit(), candidate.commitDate(),
                relative == null ? PathClass.CODE : pathClass(relative),
                relative == null ? null : profile(relative, mask),
                variableName(candidate.match(), value, mask),
                isComment(lineOf(candidate, relative, value, root)));
    }

    /**
     * The reported path relative to the checkout, so that the name of the clone's directory says nothing about a
     * file; null for a path that is outside the checkout or leaves it.
     */
    private static String relativePath(String file, Path root, Path checkout) {
        if (file == null || file.isEmpty()) {
            return null;
        }
        try {
            Path path = Path.of(file).normalize();
            if (path.isAbsolute()) {
                Path base = Stream.of(root, checkout)
                        .filter(candidate -> candidate != null && path.startsWith(candidate))
                        .findFirst()
                        .orElse(null);
                if (base == null) {
                    return null;
                }
                return base.relativize(path).toString();
            }
            return path.startsWith("..") ? null : path.toString();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** The checkout as given, which an absolute reported path may use in place of its real path. */
    private static Path absolute(String repoDir) {
        if (repoDir == null || repoDir.isBlank()) {
            return null;
        }
        try {
            return Path.of(repoDir).toAbsolutePath().normalize();
        } catch (InvalidPathException | IOError e) {
            return null;
        }
    }

    /** The first class that applies, in the order of {@link PathClass}. */
    private static PathClass pathClass(String file) {
        String path = "/" + file.replace('\\', '/');
        String lower = path.toLowerCase(Locale.ROOT);
        String name = lower.substring(lower.lastIndexOf('/') + 1);
        PathClass testLike = testLikeClass(path);
        if (testLike != null) {
            return testLike;
        }
        if (lower.contains("/docs/") || lower.contains("/doc/") || DOC_EXTENSIONS.stream().anyMatch(name::endsWith)) {
            return PathClass.DOCS;
        }
        if (lower.contains("/.github/") || lower.contains("/.circleci/") || lower.contains("/.gitlab-ci")
                || name.startsWith("jenkinsfile") || name.startsWith("azure-pipelines")) {
            return PathClass.CI;
        }
        if (name.startsWith(".env") || CONFIG_EXTENSIONS.stream().anyMatch(name::endsWith)) {
            return PathClass.CONFIG;
        }
        return PathClass.CODE;
    }

    /**
     * The class of a test-like path, or null. Such a class weakens a finding, so only unambiguous names give it:
     * a word within the file name of production code is not enough.
     */
    private static PathClass testLikeClass(String path) {
        int slash = path.lastIndexOf('/');
        String[] directories = path.substring(0, slash).split("/");
        String name = path.substring(slash + 1);
        Set<String> directoryTokens = Arrays.stream(directories)
                .flatMap(directory -> tokens(directory).stream())
                .collect(Collectors.toSet());
        Set<String> wholeDirectories = Arrays.stream(directories)
                .map(directory -> directory.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Set<String> nameTokens = tokens(name);
        Set<String> nameParts = Arrays.stream(name.toLowerCase(Locale.ROOT).split("\\."))
                .collect(Collectors.toSet());

        if (shareAny(directoryTokens, FIXTURE_TOKENS) || shareAny(nameTokens, FIXTURE_TOKENS)) {
            return PathClass.FIXTURE;
        }
        if (shareAny(directoryTokens, MOCK_TOKENS) || shareAny(nameTokens, MOCK_TOKENS)) {
            return PathClass.MOCK;
        }
        if (shareAny(directoryTokens, TEST_TOKENS) || shareAny(nameTokens, TEST_TOKENS)
                || shareAny(wholeDirectories, SPEC_WORDS) || shareAny(nameParts, SPEC_WORDS)) {
            return PathClass.TEST;
        }
        if (shareAny(directoryTokens, EXAMPLE_TOKENS) || shareAny(wholeDirectories, DEMO_DIRECTORIES)
                || shareAny(nameParts, EXAMPLE_NAME_PARTS)) {
            return PathClass.EXAMPLE;
        }
        return null;
    }

    private static Set<String> tokens(String segment) {
        return PATH_TOKEN_BOUNDARY.splitAsStream(segment)
                .map(token -> token.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
    }

    private static boolean shareAny(Set<String> words, Set<String> wanted) {
        return !Collections.disjoint(words, wanted);
    }

    /** The environment the path names, unless a known value is what stands in its place. */
    private static String profile(String file, SecretMask mask) {
        String profile = profile(mask.redact(file));
        return profile == null || profile.indexOf(MARKER_START) >= 0 || mask.holdsValueIgnoringCase(profile)
                ? null : profile;
    }

    /** In the file name first, else in a directory. */
    private static String profile(String file) {
        String[] segments = file.replace('\\', '/').toLowerCase(Locale.ROOT).split("/");
        if (segments.length == 0) {
            return null;
        }
        String name = segments[segments.length - 1];
        for (Pattern pattern : List.of(APPLICATION_PROFILE, ENV_PROFILE)) {
            Matcher matcher = pattern.matcher(name);
            if (matcher.matches()) {
                return matcher.group(1);
            }
        }
        return Arrays.stream(segments, 0, segments.length - 1)
                .filter(PROFILE_SEGMENTS::contains)
                .findFirst()
                .orElse(null);
    }

    /**
     * The identifier of the assignment nearest to the value. Only the text before the value is read, so the name
     * cannot carry it, and with the other values masked, as a name could be cut out of one; without the value's
     * position in the match there is no name.
     */
    private static String variableName(String match, String value, SecretMask mask) {
        if (match == null || value == null || match.indexOf(value) < 0) {
            return null;
        }
        int at = match.indexOf(value);
        int end = match.indexOf('\n', at);
        int lineStart = match.lastIndexOf('\n', at) + 1;
        if ((end < 0 ? match.length() : end) - lineStart > MAX_LINE_CHARS) {
            return null;
        }
        String[] lines = match.substring(0, at).split("\n", -1);
        for (int i = lines.length - 1; i >= 0; i--) {
            if (lines[i].length() > MAX_LINE_CHARS) {
                continue;
            }
            String name = null;
            Matcher assignment = ASSIGNMENT.matcher(mask.redact(lines[i]));
            while (assignment.find()) {
                name = assignment.group(1);
            }
            if (name != null) {
                return name;
            }
        }
        return null;
    }

    /**
     * The checkout's line that holds the value, preferably the reported one (without a value: the reported one),
     * else the first line of the matched text.
     */
    private String lineOf(SecretCandidate candidate, String file, String value, Path root) {
        String content = textOf(fileInCheckout(root, file));
        if (content != null) {
            String[] lines = content.split("\n", -1);
            String wanted = value == null ? "" : firstLine(normalized(value));
            int reported = candidate.line() - 1;
            if (reported >= 0 && reported < lines.length && lines[reported].contains(wanted)) {
                return lines[reported];
            }
            if (value != null) {
                for (String line : lines) {
                    if (line.contains(wanted)) {
                        return line;
                    }
                }
            }
        }
        return candidate.match() == null ? "" : firstLine(candidate.match());
    }

    private static String firstLine(String text) {
        int end = text.indexOf('\n');
        return end < 0 ? text : text.substring(0, end);
    }

    /** A PEM boundary starts with dashes like an SQL comment, but is not one. */
    private static boolean isComment(String line) {
        String trimmed = line.strip();
        return line.length() <= MAX_LINE_CHARS && !trimmed.startsWith("-----") && COMMENT_STARTS.stream().anyMatch(trimmed::startsWith);
    }

    // The checkout

    private static Path checkoutRoot(String repoDir) {
        if (repoDir == null || repoDir.isBlank()) {
            return null;
        }
        try {
            return Path.of(repoDir).toRealPath();
        } catch (IOException | RuntimeException e) {
            log.warn("[SecretEvidence] The checkout cannot be opened: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** The regular file a reported path points at, or null when there is none inside the checkout. */
    private static Path fileInCheckout(Path root, String file) {
        if (root == null || file == null || file.isEmpty()) {
            return null;
        }
        try {
            Path path = root.resolve(file).normalize();
            boolean inside = path.startsWith(root)
                    && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    && path.toRealPath().startsWith(root);
            return inside ? path : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The file's text with Unix line ends; null for a binary, oversized or unreadable file. */
    private static String textOf(Path file) {
        if (file == null) {
            return null;
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                return null;
            }
            String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            return text.indexOf('\0') >= 0 ? null : normalized(text);
        } catch (IOException e) {
            return null;
        }
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n");
    }

    /** Looks for the value in every text file of the working tree, leaving out Git's own and symbolic links. */
    private Head searchHead(Path root, String value, List<SecretCandidate> candidates, SecretMask mask) {
        String wanted = normalized(value);
        List<String> hidden = Stream.concat(Stream.of(value), candidates.stream().map(SecretCandidate::match))
                .filter(text -> text != null && !text.isEmpty())
                .map(text -> text.toLowerCase(Locale.ROOT))
                .toList();
        Set<String> hosts = new LinkedHashSet<>();
        int[] files = new int[2];
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                    return !directory.equals(root) && directory.endsWith(".git")
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    String content = attributes.isRegularFile() ? textOf(file) : null;
                    if (content != null && content.contains(wanted)) {
                        String relative = root.relativize(file).toString();
                        files[countsAsTest(pathClass(relative)) ? 0 : 1]++;
                        collectHosts(content, wanted, hidden, hosts, mask, relative);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException e) {
            log.warn("[SecretEvidence] The checkout cannot be searched: {}", e.getClass().getSimpleName());
            return Head.empty();
        }
        return new Head(files[0], files[1], hosts);
    }

    private static boolean countsAsTest(PathClass pathClass) {
        return switch (pathClass) {
            case FIXTURE, MOCK, TEST, EXAMPLE, DOCS -> true;
            case CI, CONFIG, CODE -> false;
        };
    }

    /**
     * Adds the hosts written within a few lines of the value, up to the limit. Each line is masked before a host is
     * read from it, as hosts are lower-cased.
     */
    private static void collectHosts(String content, String value, List<String> hidden, Set<String> hosts,
                                     SecretMask mask, String file) {
        BitSet window = new BitSet();
        int height = (int) value.chars().filter(c -> c == '\n').count();
        int line = 0;
        int counted = 0;
        for (int at = content.indexOf(value); at >= 0; at = content.indexOf(value, at + value.length())) {
            for (; counted < at; counted++) {
                if (content.charAt(counted) == '\n') {
                    line++;
                }
            }
            window.set(Math.max(0, line - HOST_WINDOW_LINES), line + height + HOST_WINDOW_LINES + 1);
        }
        // The value is cut out before hosts are read, so that no part of it is taken for a host.
        String[] lines = content.replace(value, withoutCredentials(value) + "\n".repeat(height)).split("\n", -1);
        for (int i = window.nextSetBit(0); i >= 0 && i < lines.length; i = window.nextSetBit(i + 1)) {
            if (lines[i].length() > MAX_LINE_CHARS) {
                continue;
            }
            if (hosts.size() >= MAX_HOSTS || !HOST_MENTION.matcher(lines[i]).find()) {
                continue;
            }
            Matcher mention = HOST_MENTION.matcher(mask.redactLines(file, (i + 1) + "| " + lines[i]));
            while (hosts.size() < MAX_HOSTS && mention.find()) {
                String host = hostOf(mention);
                if (host != null && hidden.stream().noneMatch(host::contains) && !mask.holdsValueIgnoringCase(host)) {
                    hosts.add(host);
                }
            }
        }
    }

    /** What may stay of the value in the searched text: the scheme and host of a one-line URL, else nothing. */
    private static String withoutCredentials(String value) {
        int scheme = value.indexOf("://");
        if (scheme < 0 || value.indexOf('\n') >= 0) {
            return "*";
        }
        int host = Math.max(value.lastIndexOf('@') + 1, scheme + 3);
        return value.substring(0, scheme + 3) + URL_PATH.split(value.substring(host), 2)[0];
    }

    private static String hostOf(Matcher mention) {
        String authority = mention.group(1);
        if (authority == null) {
            return mention.group().toLowerCase(Locale.ROOT);
        }
        Matcher host = HOST_AND_PORT.matcher(authority.substring(authority.lastIndexOf('@') + 1));
        return host.matches() ? host.group(1).toLowerCase(Locale.ROOT) : null;
    }
}
