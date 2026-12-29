package io.mixeway.mixewayflowapi.integrations.scanner.secrets.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * What is public knowledge about secret values: the prefixes by which providers mark their tokens, and the values
 * their documentation publishes as examples. Both lists are resources, read once.
 */
@Component
public class SecretTokenFormats {

    /** The format a value's prefix identifies. */
    public record Format(String provider, SecretEvidence.Variant variant, String prefix) {}

    private record Prefix(String prefix, String provider) {}

    private record Formats(List<Prefix> live, List<Prefix> test, @JsonProperty("public") List<Prefix> publicKeys) {}

    private record Entry(String prefix, Format format) {}

    private final List<Entry> prefixes;
    private final Set<String> knownExamples;

    public SecretTokenFormats() {
        ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
        Formats formats = read(yaml, "secrets/secret-token-formats.yml", new TypeReference<>() {});
        this.prefixes = Stream.of(
                        entries(formats.live(), SecretEvidence.Variant.LIVE),
                        entries(formats.test(), SecretEvidence.Variant.TEST),
                        entries(formats.publicKeys(), SecretEvidence.Variant.PUBLIC))
                .flatMap(List::stream)
                .toList();
        List<String> examples = read(yaml, "secrets/secret-known-examples.yml", new TypeReference<>() {});
        this.knownExamples = Set.copyOf(examples);
    }

    /** The format of the longest prefix the value starts with. */
    public Optional<Format> formatOf(String value) {
        return prefixes.stream()
                .filter(entry -> value.startsWith(entry.prefix()))
                .max(Comparator.comparingInt(entry -> entry.prefix().length()))
                .map(Entry::format);
    }

    /** Whether the value is a published documentation example. */
    public boolean isKnownExample(String value) {
        return knownExamples.contains(value);
    }

    private static List<Entry> entries(List<Prefix> prefixes, SecretEvidence.Variant variant) {
        return prefixes.stream()
                .map(prefix -> new Entry(prefix.prefix(), new Format(prefix.provider(), variant, prefix.prefix())))
                .toList();
    }

    private static <T> T read(ObjectMapper yaml, String resource, TypeReference<T> type) {
        try (InputStream input = new ClassPathResource(resource).getInputStream()) {
            return yaml.readValue(input, type);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + resource, e);
        }
    }
}
