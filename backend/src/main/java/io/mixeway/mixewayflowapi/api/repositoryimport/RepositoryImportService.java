package io.mixeway.mixewayflowapi.api.repositoryimport;

import io.mixeway.mixewayflowapi.api.coderepo.dto.CreateCodeRepoRequestDto;
import io.mixeway.mixewayflowapi.api.criticality.AssetCriticalityService;
import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.*;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.entity.RepositoryProvider;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.RepositoryProviderRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.CreateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.user.FindUserService;
import io.mixeway.mixewayflowapi.exceptions.QuotaExceededException;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.BitbucketApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitLabApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GiteaApiClientService;
import io.mixeway.mixewayflowapi.utils.PermissionFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Behind the add-repositories wizard: finds the repositories a token can read on a provider, and adds the chosen ones
 * to a team. Adding is for team managers, to their own teams, and for administrators; a saved provider connection,
 * whose token belongs to the platform, only for administrators.
 */
@Service
@RequiredArgsConstructor
@Log4j2
public class RepositoryImportService {

    /** The most repositories one discovery lists; a provider with more is reported as truncated. */
    static final int MAX_LISTED = 1000;
    /** The most repositories one import request adds; the wizard sends them in small batches to show progress. */
    static final int MAX_PER_IMPORT = 25;
    private static final Duration LIST_TIMEOUT = Duration.ofSeconds(45);
    private static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CREATE_TIMEOUT = Duration.ofSeconds(90);
    private static final Comparator<RemoteRepository> BY_PATH = Comparator.comparing(RemoteRepository::path, String.CASE_INSENSITIVE_ORDER);

    private final GitLabApiClientService gitLabApiClientService;
    private final GitHubApiClientService gitHubApiClientService;
    private final GiteaApiClientService giteaApiClientService;
    private final BitbucketApiClientService bitbucketApiClientService;
    private final CreateCodeRepoService createCodeRepoService;
    private final CodeRepoRepository codeRepoRepository;
    private final RepositoryProviderRepository repositoryProviderRepository;
    private final AssetCriticalityService assetCriticalityService;
    private final PermissionFactory permissionFactory;
    private final FindUserService findUserService;
    private final JdbcTemplate jdbcTemplate;

    private record Source(CodeRepo.RepoType provider, String url, String token) {
    }

    public DiscoverResponse discover(DiscoverRequest request, java.security.Principal principal) {
        requireManager(principal);
        Source source = source(request.providerId(), request.provider(), request.url(), request.token(), principal);
        URI uri = parse(source.url());
        if (uri == null) {
            return DiscoverResponse.failed(DiscoverStatus.INVALID_URL, source.provider(), null);
        }
        CodeRepo.RepoType provider = source.provider() != null ? source.provider() : detect(uri);
        String instanceUrl = instanceUrl(uri, provider);
        if (provider == null) {
            return DiscoverResponse.failed(DiscoverStatus.PROVIDER_UNKNOWN, null, instanceUrl);
        }
        String pastedPath = repositoryPath(uri, provider);

        Set<String> added = addedUrls(instanceUrl);
        List<RemoteRepository> listed;
        try {
            listed = list(provider, instanceUrl, source.token())
                    .take(MAX_LISTED + 1L)
                    .map(repo -> remote(repo, added))
                    .collectList()
                    .block(LIST_TIMEOUT);
        } catch (RuntimeException e) {
            DiscoverStatus status = classify(e) == Failure.TOKEN ? DiscoverStatus.TOKEN_REJECTED : DiscoverStatus.UNREACHABLE;
            log.info("[RepositoryImport] Listing {} repositories at {} for {} failed: {}", provider, instanceUrl,
                    principal.getName(), e.getMessage());
            return DiscoverResponse.failed(status, provider, instanceUrl);
        }
        listed = listed == null ? List.of() : listed;
        boolean truncated = listed.size() > MAX_LISTED;
        List<RemoteRepository> repositories = listed.stream().limit(MAX_LISTED).sorted(BY_PATH).toList();

        Long pasted = null;
        if (pastedPath != null) {
            String pastedUrl = normalize(source.url());
            pasted = repositories.stream()
                    .filter(repo -> repo.path().equalsIgnoreCase(pastedPath) || normalize(repo.webUrl()).equals(pastedUrl))
                    .map(RemoteRepository::remoteId)
                    .findFirst().orElse(null);
            if (pasted == null) {
                DiscoverResponse notFound = new DiscoverResponse(DiscoverStatus.REPOSITORY_NOT_FOUND, provider, instanceUrl, null, repositories, truncated);
                if (!namesRepository(pastedPath)) {
                    return notFound;
                }
                // The list is not the last word: it holds the repositories the token's user belongs to, and no more
                // than MAX_LISTED of them. Whether the token reads this one, the provider says when asked for it.
                RemoteRepository found;
                try {
                    found = lookUp(provider, instanceUrl, pastedPath, source.token())
                            .filter(repo -> repo.path() != null)
                            .map(repo -> remote(repo, added))
                            .block(LOOKUP_TIMEOUT);
                } catch (RuntimeException e) {
                    log.info("[RepositoryImport] Asking {} at {} for one repository for {} failed: {}", provider, instanceUrl,
                            principal.getName(), e.getMessage());
                    return classify(e) == Failure.TOKEN ? notFound : DiscoverResponse.failed(DiscoverStatus.UNREACHABLE, provider, instanceUrl);
                }
                if (found == null) {
                    return DiscoverResponse.failed(DiscoverStatus.UNREACHABLE, provider, instanceUrl);
                }
                long foundId = found.remoteId();
                // A renamed repository answers at its old address too, and the list has it under the new one.
                if (repositories.stream().noneMatch(repo -> repo.remoteId() == foundId)) {
                    repositories = Stream.concat(repositories.stream(), Stream.of(found)).sorted(BY_PATH).toList();
                }
                pasted = foundId;
            }
        }
        return new DiscoverResponse(DiscoverStatus.OK, provider, instanceUrl, pasted, repositories, truncated);
    }

    public List<ImportResult> importRepositories(ImportRequest request, java.security.Principal principal) {
        if (request.teamId() == null || request.provider() == null || request.repositories() == null
                || request.repositories().isEmpty() || request.repositories().size() > MAX_PER_IMPORT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A team, a provider and 1 to " + MAX_PER_IMPORT + " repositories are required");
        }
        Team team = permissionFactory.findById(request.teamId(), principal)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        requireManager(principal);
        permissionFactory.canUserManageTeam(team, principal);
        Source source = source(request.providerId(), request.provider(), request.instanceUrl(), request.token(), principal);
        String instanceUrl = request.providerId() != null ? instanceUrl(parse(source.url()), source.provider()) : request.instanceUrl();

        List<ImportResult> results = new ArrayList<>();
        for (ImportItem item : request.repositories()) {
            results.add(importOne(item, source.provider(), instanceUrl, source.token(), team, request.criticality(), principal));
        }
        log.info("[RepositoryImport] {} added {} of {} repositories to team {}", principal.getName(),
                results.stream().filter(result -> result.status() == ImportStatus.CREATED).count(), results.size(), team.getName());
        return results;
    }

    private ImportResult importOne(ImportItem item, CodeRepo.RepoType provider, String instanceUrl, String token, Team team,
                                   Criticality criticality, java.security.Principal principal) {
        try {
            CreateCodeRepoRequestDto dto = CreateCodeRepoRequestDto.of(item.path(), instanceUrl, token, item.remoteId(), team.getId());
            createCodeRepoService.createCodeRepo(dto, provider).block(CREATE_TIMEOUT);
        } catch (RuntimeException e) {
            Failure failure = classify(e);
            if (failure != Failure.EXISTS) {
                log.warn("[RepositoryImport] Adding {} for {} failed: {}", item.path(), principal.getName(), rootMessage(e));
            }
            return new ImportResult(item.path(), failure == Failure.EXISTS ? ImportStatus.EXISTS : ImportStatus.FAILED,
                    null, failure.message);
        }
        Long id = findCreated(item.webUrl());
        if (id != null && criticality != null && criticality != Criticality.NORMAL) {
            assetCriticalityService.changeRepository(id, criticality, principal);
        }
        return new ImportResult(item.path(), ImportStatus.CREATED, id, null);
    }

    private Long findCreated(String webUrl) {
        if (webUrl == null) {
            return null;
        }
        String normalized = normalize(webUrl);
        return jdbcTemplate.queryForList(
                        "SELECT id FROM coderepo WHERE lower(regexp_replace(repourl, '(\\.git)?/*$', '')) = ? ORDER BY id DESC LIMIT 1",
                        Long.class, normalized)
                .stream().findFirst().orElse(null);
    }

    // --- where the repositories come from -------------------------------------------------------------------------

    private Source source(Long providerId, CodeRepo.RepoType provider, String url, String token, java.security.Principal principal) {
        if (providerId != null) {
            if (!"ADMIN".equals(findUserService.findUser(principal.getName()).getHighestRole())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            RepositoryProvider saved = repositoryProviderRepository.findById(providerId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            return new Source(saved.getProviderType(), saved.getApiUrl(), saved.getEncryptedAccessToken());
        }
        if (url == null || url.isBlank() || token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A URL and an access token are required");
        }
        return new Source(provider, url.trim(), token.trim());
    }

    private void requireManager(java.security.Principal principal) {
        String role = findUserService.findUser(principal.getName()).getHighestRole();
        if (!"ADMIN".equals(role) && !"TEAM_MANAGER".equals(role)) {
            throw new UnauthorizedException("Only a team manager adds repositories");
        }
    }

    private record Listed(long remoteId, String path, String webUrl, String defaultBranch, boolean archived) {
    }

    private Flux<Listed> list(CodeRepo.RepoType provider, String instanceUrl, String token) {
        return switch (provider) {
            case GITLAB -> gitLabApiClientService.fetchMemberProjects(instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case GITHUB -> gitHubApiClientService.fetchAllRepositories(instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case GITEA -> giteaApiClientService.fetchAllRepositories(instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case BITBUCKET -> bitbucketApiClientService.fetchAllRepositories(instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
        };
    }

    /**
     * One repository by its path. The lists above hold the repositories the token's user belongs to; one the token
     * reads without that, such as a public repository of another owner, is found only by asking for it.
     */
    private Mono<Listed> lookUp(CodeRepo.RepoType provider, String instanceUrl, String path, String token) {
        return switch (provider) {
            case GITLAB -> gitLabApiClientService.getProjectInfoByPath(path, instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case GITHUB -> gitHubApiClientService.getProjectInfo(path, instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case GITEA -> giteaApiClientService.getProjectInfo(path, instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
            case BITBUCKET -> bitbucketApiClientService.getProjectInfo(path, instanceUrl, token)
                    .map(p -> new Listed(p.getId(), p.getPathWithNamespace(), p.getWebUrl(), p.getDefaultBranch(), p.isArchived()));
        };
    }

    private static RemoteRepository remote(Listed repo, Set<String> added) {
        return new RemoteRepository(repo.remoteId(), repo.path(), repo.webUrl(), repo.defaultBranch(), repo.archived(),
                added.contains(normalize(repo.webUrl())));
    }

    /** Normalised web URLs of the repositories already added from this instance. */
    private Set<String> addedUrls(String instanceUrl) {
        return jdbcTemplate.queryForList("SELECT repourl FROM coderepo WHERE lower(repourl) LIKE ?", String.class,
                        instanceUrl.toLowerCase(Locale.ROOT).replace("%", "\\%").replace("_", "\\_") + "/%")
                .stream().map(RepositoryImportService::normalize).collect(Collectors.toSet());
    }

    // --- reading URLs ---------------------------------------------------------------------------------------------

    static URI parse(String url) {
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            if (uri.getHost() == null || scheme == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return null;
            }
            return uri;
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }

    /** The provider an address belongs to: one already used for repositories or a saved connection, else its name. */
    CodeRepo.RepoType detect(URI uri) {
        String origin = origin(uri);
        List<String> known = jdbcTemplate.queryForList(
                "SELECT type FROM coderepo WHERE lower(repourl) LIKE ? AND type IS NOT NULL LIMIT 1", String.class,
                origin.toLowerCase(Locale.ROOT) + "/%");
        if (!known.isEmpty()) {
            return CodeRepo.RepoType.valueOf(known.get(0));
        }
        Optional<CodeRepo.RepoType> saved = repositoryProviderRepository.findAll().stream()
                .filter(provider -> provider.getApiUrl() != null && provider.getApiUrl().toLowerCase(Locale.ROOT).startsWith(origin.toLowerCase(Locale.ROOT)))
                .map(RepositoryProvider::getProviderType)
                .findFirst();
        return saved.orElseGet(() -> byHostName(uri.getHost()));
    }

    static CodeRepo.RepoType byHostName(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        if (name.contains("gitlab")) {
            return CodeRepo.RepoType.GITLAB;
        }
        if (name.contains("github")) {
            return CodeRepo.RepoType.GITHUB;
        }
        if (name.contains("bitbucket")) {
            return CodeRepo.RepoType.BITBUCKET;
        }
        if (name.contains("gitea") || name.contains("forgejo") || name.contains("codeberg")) {
            return CodeRepo.RepoType.GITEA;
        }
        return null;
    }

    static String origin(URI uri) {
        return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
    }

    /**
     * Where the provider lives. The web address of public GitHub stands for its API; Bitbucket Server may sit under
     * a path, which ends where its repository paths begin.
     */
    static String instanceUrl(URI uri, CodeRepo.RepoType provider) {
        if (uri == null) {
            return null;
        }
        String origin = origin(uri);
        if (origin.endsWith("://api.github.com")) {
            return origin.replace("://api.github.com", "://github.com");
        }
        if (origin.endsWith("://api.bitbucket.org")) {
            return origin.replace("://api.bitbucket.org", "://bitbucket.org");
        }
        String path = Optional.ofNullable(uri.getPath()).orElse("");
        if (provider == CodeRepo.RepoType.BITBUCKET && !origin.contains("bitbucket.org")) {
            for (String marker : List.of("/projects/", "/scm/", "/rest/", "/users/")) {
                int at = path.toLowerCase(Locale.ROOT).indexOf(marker);
                if (at >= 0) {
                    return origin + path.substring(0, at);
                }
            }
            return origin + path.replaceAll("/+$", "");
        }
        return origin;
    }

    /** The owner/name path of the repository a URL points at, or null when it points at the instance. */
    static String repositoryPath(URI uri, CodeRepo.RepoType provider) {
        String path = Optional.ofNullable(uri.getPath()).orElse("").replaceAll("\\.git$", "").replaceAll("/+$", "");
        if (provider == CodeRepo.RepoType.BITBUCKET && !uri.getHost().toLowerCase(Locale.ROOT).contains("bitbucket.org")) {
            java.util.regex.Matcher projects = java.util.regex.Pattern.compile("/projects/([^/]+)/repos/([^/]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(path);
            if (projects.find()) {
                return projects.group(1) + "/" + projects.group(2);
            }
            java.util.regex.Matcher scm = java.util.regex.Pattern.compile("/scm/([^/]+)/([^/]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(path);
            return scm.find() ? scm.group(1) + "/" + scm.group(2) : null;
        }
        if (provider == CodeRepo.RepoType.GITLAB) {
            int ui = path.indexOf("/-/");
            if (ui >= 0) {
                path = path.substring(0, ui);
            }
            String trimmed = path.replaceAll("^/+", "");
            return trimmed.contains("/") ? trimmed : null;
        }
        String[] segments = Arrays.stream(path.split("/")).filter(segment -> !segment.isBlank()).toArray(String[]::new);
        if (provider == CodeRepo.RepoType.GITHUB && uri.getHost().toLowerCase(Locale.ROOT).startsWith("api.")) {
            return null;
        }
        return segments.length >= 2 ? segments[0] + "/" + segments[1] : null;
    }

    /**
     * Whether a path is made of names the providers give to owners, groups and repositories: letters, digits, dots,
     * dashes, underscores and the tilde of a personal Bitbucket project. Anything else names no repository, and is
     * kept out of the request to the provider and out of the log.
     */
    static boolean namesRepository(String path) {
        return Arrays.stream(path.split("/", -1))
                .allMatch(name -> name.matches("[A-Za-z0-9._~-]+") && !name.matches("\\.+"));
    }

    /** A repository URL compared without case, a trailing slash or .git. */
    static String normalize(String url) {
        return url == null ? "" : url.trim().toLowerCase(Locale.ROOT).replaceAll("(\\.git)?/*$", "");
    }

    // --- failures -------------------------------------------------------------------------------------------------

    private enum Failure {
        EXISTS("Already added."),
        TOKEN("The provider rejected the token, or it cannot read this repository."),
        QUOTA("Your plan does not allow more repositories."),
        OTHER("Could not add the repository. The server log has the details.");

        private final String message;

        Failure(String message) {
            this.message = message;
        }
    }

    private static Failure classify(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof QuotaExceededException) {
                return Failure.QUOTA;
            }
            if (cause instanceof WebClientResponseException response) {
                int status = response.getStatusCode().value();
                if (status == 401 || status == 403 || status == 404) {
                    return Failure.TOKEN;
                }
            }
            String message = Optional.ofNullable(cause.getMessage()).orElse("").toLowerCase(Locale.ROOT);
            if (message.contains("already exists")) {
                return Failure.EXISTS;
            }
            if (message.contains("http 401") || message.contains("http 403") || message.contains("http 404")) {
                return Failure.TOKEN;
            }
        }
        return Failure.OTHER;
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage();
    }
}
