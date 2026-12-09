package io.mixeway.mixewayflowapi.integrations.repo.apiclient;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.integrations.repo.dto.CommentMessage;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoGitHubResponseDto;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoResponseDto;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.dto.CodeScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.sca.dto.DependabotAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningLocation;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Log4j2
@RequiredArgsConstructor
public class GitHubApiClientService {
    private final WebClient webClient;
    private static final Pattern NEXT_LINK_PATTERN = Pattern.compile("<([^>]*)>;\\s*rel=\"next\"");

    /**
     * Fetches all repositories for the authenticated user from GitHub, handling pagination.
     * @param repoUrl The base API URL for GitHub (e.g., https://api.github.com).
     * @param accessToken The personal access token.
     * @return A Flux emitting all found repositories.
     */
    public Flux<ImportCodeRepoGitHubResponseDto> fetchAllRepositories(String repoUrl, String accessToken) {
        String initialUri = UriComponentsBuilder.fromHttpUrl(toApiBaseUrl(repoUrl))
                .path("/user/repos")
                .queryParam("per_page", 100)
                .build()
                .toUriString();
        return fetchGitHubRepositoriesPage(initialUri, accessToken);
    }
    private Flux<ImportCodeRepoGitHubResponseDto> fetchGitHubRepositoriesPage(String uri, String accessToken) {
        return webClient.get()
                .uri(uri)
                .header("Authorization", "token " + accessToken)
                .retrieve()
                .toEntityList(ImportCodeRepoGitHubResponseDto.class)
                .flatMapMany(responseEntity -> {
                    Flux<ImportCodeRepoGitHubResponseDto> currentPageRepos = Flux.fromIterable(responseEntity.getBody());
                    Optional<String> nextUrl = parseNextLinkFromHeader(responseEntity.getHeaders());

                    if (nextUrl.isPresent()) {
                        return Flux.concat(currentPageRepos, fetchGitHubRepositoriesPage(nextUrl.get(), accessToken));
                    }
                    return currentPageRepos;
                })
                .doOnError(error -> log.error("Error fetching GitHub repositories from URI {}: {}", uri, error.getMessage()));
    }
    private Optional<String> parseNextLinkFromHeader(HttpHeaders headers) {
        String linkHeader = headers.getFirst("Link");
        if (linkHeader == null) {
            return Optional.empty();
        }
        Matcher matcher = NEXT_LINK_PATTERN.matcher(linkHeader);
        if (matcher.find()) {
            return Optional.of(matcher.group(1));
        }
        return Optional.empty();
    }


    public Mono<ImportCodeRepoGitHubResponseDto> getProjectInfo(String name, String repoUrl, String accessToken) {
        String apiUrl = String.format("%s/repos/%s", toApiBaseUrl(repoUrl), name);

        return webClient.get()
                .uri(apiUrl)
                .header("Authorization",  "token " + accessToken)
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "project info", apiUrl, response))
                .bodyToMono(ImportCodeRepoGitHubResponseDto.class);
    }

    public Mono<HashMap<String, Integer>> getProjectLanguages(String name, String repoUrl, String accessToken) {
        String apiUrl = String.format("%s/repos/%s/languages", toApiBaseUrl(repoUrl), name);

        return webClient.get()
                .uri(apiUrl)
                .header("Authorization", "token " + accessToken)
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "project languages", apiUrl, response))
                .bodyToMono(new ParameterizedTypeReference<HashMap<String, Double>>() {})
                .map(this::calculateLanguagePercentages);
    }

    /** The repository's open Dependabot alerts, all pages of them, read with the repository's own token. */
    public Flux<DependabotAlert> fetchOpenDependabotAlerts(CodeRepo codeRepo) {
        String initialUri = String.format("%s/repos/%s/dependabot/alerts?state=open&per_page=100",
                toApiBaseUrl(codeRepo.getRepourl()), codeRepo.getName());
        return fetchDependabotAlertsPage(initialUri, codeRepo.getAccessToken());
    }

    private Flux<DependabotAlert> fetchDependabotAlertsPage(String uri, String accessToken) {
        // The next-page link already carries an encoded cursor; passed as a template it would be encoded again.
        return webClient.get()
                .uri(URI.create(uri))
                .header("Authorization", "token " + accessToken)
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "Dependabot alerts", uri, response))
                .toEntityList(DependabotAlert.class)
                .flatMapMany(responseEntity -> {
                    List<DependabotAlert> body = responseEntity.getBody();
                    Flux<DependabotAlert> currentPage = body == null ? Flux.empty() : Flux.fromIterable(body);
                    Optional<String> nextUrl = parseNextLinkFromHeader(responseEntity.getHeaders());
                    if (nextUrl.isPresent()) {
                        return Flux.concat(currentPage, fetchDependabotAlertsPage(nextUrl.get(), accessToken));
                    }
                    return currentPage;
                });
    }

    /**
     * The repository's open code scanning alerts for one branch, all pages of them, read with the repository's own token.
     * The branch ref is encoded because a name may contain a slash; the next-page link is already encoded and is not.
     */
    public Flux<CodeScanningAlert> fetchOpenCodeScanningAlerts(CodeRepo codeRepo, String branch) {
        String ref = URLEncoder.encode("refs/heads/" + branch, StandardCharsets.UTF_8).replace("+", "%20");
        String initialUri = String.format("%s/repos/%s/code-scanning/alerts?state=open&per_page=100&ref=%s",
                toApiBaseUrl(codeRepo.getRepourl()), codeRepo.getName(), ref);
        return fetchCodeScanningAlertsPage(initialUri, codeRepo.getAccessToken());
    }

    private Flux<CodeScanningAlert> fetchCodeScanningAlertsPage(String uri, String accessToken) {
        // The next-page link already carries an encoded cursor; passed as a template it would be encoded again.
        return webClient.get()
                .uri(URI.create(uri))
                .header("Authorization", "token " + accessToken)
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "code scanning alerts", uri, response))
                .toEntityList(CodeScanningAlert.class)
                .flatMapMany(responseEntity -> {
                    List<CodeScanningAlert> body = responseEntity.getBody();
                    Flux<CodeScanningAlert> currentPage = body == null ? Flux.empty() : Flux.fromIterable(body);
                    Optional<String> nextUrl = parseNextLinkFromHeader(responseEntity.getHeaders());
                    if (nextUrl.isPresent()) {
                        return Flux.concat(currentPage, fetchCodeScanningAlertsPage(nextUrl.get(), accessToken));
                    }
                    return currentPage;
                });
    }

    /**
     * The repository's open secret scanning alerts for provider patterns, all pages of them.
     * Generic and AI-detected patterns are not in this response; they are read with {@code secret_type}.
     */
    public Flux<SecretScanningAlert> fetchOpenSecretScanningAlerts(CodeRepo codeRepo) {
        String initialUri = String.format("%s/repos/%s/secret-scanning/alerts?state=open&per_page=100",
                toApiBaseUrl(codeRepo.getRepourl()), codeRepo.getName());
        return fetchSecretScanningAlertsPage(initialUri, codeRepo.getAccessToken());
    }

    /** The repository's open secret scanning alerts of one generic or AI-detected secret type, all pages of them. */
    public Flux<SecretScanningAlert> fetchOpenSecretScanningAlerts(CodeRepo codeRepo, String secretType) {
        String type = URLEncoder.encode(secretType, StandardCharsets.UTF_8).replace("+", "%20");
        String initialUri = String.format("%s/repos/%s/secret-scanning/alerts?state=open&per_page=100&secret_type=%s",
                toApiBaseUrl(codeRepo.getRepourl()), codeRepo.getName(), type);
        return fetchSecretScanningAlertsPage(initialUri, codeRepo.getAccessToken());
    }

    private Flux<SecretScanningAlert> fetchSecretScanningAlertsPage(String uri, String accessToken) {
        return webClient.get()
                .uri(URI.create(uri))
                .header("Authorization", "token " + accessToken)
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "secret scanning alerts", uri, response))
                .toEntityList(SecretScanningAlert.class)
                .flatMapMany(responseEntity -> {
                    List<SecretScanningAlert> body = responseEntity.getBody();
                    Flux<SecretScanningAlert> currentPage = body == null ? Flux.empty() : Flux.fromIterable(body);
                    Optional<String> nextUrl = parseNextLinkFromHeader(responseEntity.getHeaders());
                    if (nextUrl.isPresent()) {
                        return Flux.concat(currentPage, fetchSecretScanningAlertsPage(nextUrl.get(), accessToken));
                    }
                    return currentPage;
                });
    }

    /** Where one secret scanning alert sits in the repository, all pages of locations. */
    public Flux<SecretScanningLocation> fetchSecretScanningLocations(CodeRepo codeRepo, int alertNumber) {
        String initialUri = String.format("%s/repos/%s/secret-scanning/alerts/%d/locations?per_page=100",
                toApiBaseUrl(codeRepo.getRepourl()), codeRepo.getName(), alertNumber);
        return fetchSecretScanningLocationsPage(initialUri, codeRepo.getAccessToken());
    }

    private Flux<SecretScanningLocation> fetchSecretScanningLocationsPage(String uri, String accessToken) {
        return webClient.get()
                .uri(URI.create(uri))
                .header("Authorization", "token " + accessToken)
                .header("Accept", "application/vnd.github+json")
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(),
                        response -> RepoApiErrorHandler.failedToFetch("GitHub", "secret scanning locations", uri, response))
                .toEntityList(SecretScanningLocation.class)
                .flatMapMany(responseEntity -> {
                    List<SecretScanningLocation> body = responseEntity.getBody();
                    Flux<SecretScanningLocation> currentPage = body == null ? Flux.empty() : Flux.fromIterable(body);
                    Optional<String> nextUrl = parseNextLinkFromHeader(responseEntity.getHeaders());
                    if (nextUrl.isPresent()) {
                        return Flux.concat(currentPage, fetchSecretScanningLocationsPage(nextUrl.get(), accessToken));
                    }
                    return currentPage;
                });
    }

    /**
     * Converts a GitHub host URL (or already-resolved API URL) to the corresponding API base URL.
     * Accepts either the host (e.g. https://github.com, https://opl.ghe.com) or the
     * already-resolved API URL (e.g. https://api.github.com, https://opl.ghe.com/api/v3),
     * and always returns the API base without a trailing slash.
     *
     * For github.com / api.github.com  -> https://api.github.com
     * For GHE host                     -> https://host[:port]/api/v3
     * For GHE already-resolved API URL -> https://host[:port]/api/v3 (no doubling)
     */
    private String toApiBaseUrl(String repoUrl) {
        try {
            URL url = new URL(repoUrl);
            String host = url.getHost();
            String protocol = url.getProtocol();
            String path = url.getPath() == null ? "" : url.getPath();

            // Public GitHub: accept both github.com and api.github.com.
            if ("github.com".equalsIgnoreCase(host) || "api.github.com".equalsIgnoreCase(host)) {
                return "https://api.github.com";
            }

            String hostPart = protocol + "://" + host + (url.getPort() > 0 ? ":" + url.getPort() : "");

            // GitHub Enterprise where the caller already passed the API URL (.../api/v3[/...]).
            if (path.contains("/api/v3")) {
                return hostPart + "/api/v3";
            }

            // GitHub Enterprise: API lives at /api/v3.
            return hostPart + "/api/v3";
        } catch (MalformedURLException e) {
            log.warn("Failed to parse repoUrl '{}', falling back to replacing github.com", repoUrl);
            return repoUrl.replace("https://github.com", "https://api.github.com");
        }
    }

    private HashMap<String, Integer> calculateLanguagePercentages(HashMap<String, Double> languageData) {
        double totalLines = languageData.values().stream().mapToDouble(Double::doubleValue).sum();

        HashMap<String, Integer> languagePercentages = new HashMap<>();
        for (Map.Entry<String, Double> entry : languageData.entrySet()) {
            double percentage = (entry.getValue() / totalLines) * 100;
            languagePercentages.put(entry.getKey(), (int) Math.floor(percentage));
        }

        return languagePercentages;
    }

    public Mono<String> commentMergeRequest(CodeRepo codeRepo, Long iid, String comment) throws MalformedURLException {
        // Construct the URL for the API endpoint
        String apiBaseUrl = toApiBaseUrl(codeRepo.getRepourl());
        String apiUrl = String.format("%s/repos/%s/issues/%d/comments",
                apiBaseUrl, codeRepo.getName(), iid);

        // Create a new CommentMessage object and set the comment body
        CommentMessage commentMessage = new CommentMessage();
        commentMessage.setBody(comment);

        // Use the WebClient to send the POST request
        return webClient.post()
                .uri(apiUrl)
                .header("Authorization", "token " + codeRepo.getAccessToken())
                .bodyValue(commentMessage)
                .retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), response -> {
                    // Log a warning if the response status is not 2xx
                    log.warn("Failed to post comment on merge request. Status: {}", response.statusCode());
                    return Mono.error(new RuntimeException("Failed to post comment on merge request"));
                })
                .bodyToMono(String.class)  // We're not interested in the body, but we need to return a Mono<String>
                .doOnSuccess(response -> log.info("Comment posted successfully on merge request: " + iid))
                .doOnError(throwable -> log.warn("Error posting comment: " + throwable.getMessage()));
    }

}
