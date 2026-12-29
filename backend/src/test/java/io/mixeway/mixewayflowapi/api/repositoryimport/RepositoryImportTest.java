package io.mixeway.mixewayflowapi.api.repositoryimport;

import io.mixeway.mixewayflowapi.api.coderepo.dto.CreateCodeRepoRequestDto;
import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.*;
import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.CreateCodeRepoService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.BitbucketApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitHubApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GitLabApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.apiclient.GiteaApiClientService;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoBitbucketResponseDto;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoGitHubResponseDto;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoGiteaResponseDto;
import io.mixeway.mixewayflowapi.integrations.repo.dto.ImportCodeRepoResponseDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.security.Principal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The add-repositories wizard lists what a token can read and adds the chosen repositories to a team the caller
 * manages. The fixture users: {@code admin} (ADMIN), {@code user} (USER) in teams 1 and 3, {@code manager}
 * (TEAM_MANAGER) in teams 2 and 3. Fixture repositories live on gitlab.com, one of them mixingsecurity/dbmixer.
 * The providers' clients are mocks: a list is what the token's user belongs to, and one repository is asked for by its
 * path.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class RepositoryImportTest {

    private static final String TOKEN = "test-token";
    private static final long MANAGERS_TEAM = 2L;
    private static final long OTHER_TEAM = 1L;
    /** An address that names each provider by its host. */
    private static final Map<CodeRepo.RepoType, String> HOSTS = Map.of(
            CodeRepo.RepoType.GITLAB, "https://gitlab.com",
            CodeRepo.RepoType.GITHUB, "https://github.com",
            CodeRepo.RepoType.GITEA, "https://codeberg.org",
            CodeRepo.RepoType.BITBUCKET, "https://bitbucket.org");

    @Autowired
    private RepositoryImportController controller;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private CodeRepoRepository codeRepoRepository;
    @MockBean
    private GitLabApiClientService gitLabApiClientService;
    @MockBean
    private GitHubApiClientService gitHubApiClientService;
    @MockBean
    private GiteaApiClientService giteaApiClientService;
    @MockBean
    private BitbucketApiClientService bitbucketApiClientService;
    @MockBean
    private CreateCodeRepoService createCodeRepoService;

    @Test
    void discoveryListsTheRepositoriesAndMarksTheOnesAlreadyAdded() {
        when(gitLabApiClientService.fetchMemberProjects("https://gitlab.com", TOKEN))
                .thenReturn(Flux.just(project(11, "mixingsecurity/dbmixer"), project(12, "group/new-service")));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://gitlab.com/group/new-service.git", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.OK, found.status());
        assertEquals(CodeRepo.RepoType.GITLAB, found.provider());
        assertEquals("https://gitlab.com", found.instanceUrl());
        assertEquals(12L, found.pasted());
        assertEquals(List.of("group/new-service", "mixingsecurity/dbmixer"), found.repositories().stream().map(RemoteRepository::path).toList());
        assertTrue(found.repositories().get(1).alreadyAdded());
        assertFalse(found.repositories().get(0).alreadyAdded());
    }

    @Test
    void aRepositoryTheTokenCannotSeeIsReported() {
        when(gitLabApiClientService.fetchMemberProjects("https://gitlab.com", TOKEN)).thenReturn(Flux.just(project(11, "group/other")));
        when(gitLabApiClientService.getProjectInfoByPath("group/secret", "https://gitlab.com", TOKEN)).thenReturn(Mono.error(refusal(404)));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://gitlab.com/group/secret/-/tree/main", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.REPOSITORY_NOT_FOUND, found.status());
    }

    /** A public repository of another owner: the token reads it, and no list of the token's own repositories has it. */
    @ParameterizedTest
    @EnumSource(CodeRepo.RepoType.class)
    void aRepositoryTheTokenReadsWithoutListingItIsFoundByAskingForIt(CodeRepo.RepoType provider) {
        String host = HOSTS.get(provider);
        theTokenLists(provider, Flux.just(remote(provider, 11, "me/mine")));
        askedForOne(provider, "owner/public-app", Mono.just(remote(provider, 41, "owner/public-app")));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, host + "/owner/public-app", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.OK, found.status());
        assertEquals(provider, found.provider());
        assertEquals(List.of("me/mine", "owner/public-app"), found.repositories().stream().map(RemoteRepository::path).toList());
        RemoteRepository pasted = found.repositories().get(1);
        assertEquals(pasted.remoteId(), found.pasted());
        assertEquals(host + "/owner/public-app", pasted.webUrl());
        assertFalse(pasted.alreadyAdded());
    }

    @ParameterizedTest
    @EnumSource(CodeRepo.RepoType.class)
    void aRepositoryTheProviderRefusesIsReportedWithTheOnesTheTokenLists(CodeRepo.RepoType provider) {
        theTokenLists(provider, Flux.just(remote(provider, 11, "me/mine")));
        askedForOne(provider, "owner/private-app", Mono.error(refusal(404)));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, HOSTS.get(provider) + "/owner/private-app", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.REPOSITORY_NOT_FOUND, found.status());
        assertNull(found.pasted());
        assertEquals(List.of("me/mine"), found.repositories().stream().map(RemoteRepository::path).toList());
    }

    @Test
    void aRepositoryBeyondTheListedOnesIsFoundByAskingForIt() {
        int beyond = RepositoryImportService.MAX_LISTED + 1;
        theTokenLists(CodeRepo.RepoType.GITHUB, Flux.range(1, beyond).map(number -> remote(CodeRepo.RepoType.GITHUB, number, "org/app-" + number)));
        askedForOne(CodeRepo.RepoType.GITHUB, "org/app-" + beyond, Mono.just(remote(CodeRepo.RepoType.GITHUB, beyond, "org/app-" + beyond)));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://github.com/org/app-" + beyond, TOKEN, null), asManager());

        assertEquals(DiscoverStatus.OK, found.status());
        assertTrue(found.truncated());
        assertEquals(beyond, found.pasted());
        assertTrue(found.repositories().stream().anyMatch(repo -> repo.remoteId() == beyond));
    }

    @Test
    void aRepositoryFoundByAskingForItIsMarkedWhenAlreadyAdded() {
        theTokenLists(CodeRepo.RepoType.GITLAB, Flux.just(project(12, "group/new-service")));
        askedForOne(CodeRepo.RepoType.GITLAB, "mixingsecurity/dbmixer", Mono.just(project(11, "mixingsecurity/dbmixer")));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://gitlab.com/mixingsecurity/dbmixer", TOKEN, null), asManager());

        assertEquals(11L, found.pasted());
        assertTrue(found.repositories().stream().filter(repo -> repo.remoteId() == 11).findFirst().orElseThrow().alreadyAdded());
    }

    /** A renamed repository answers at its old address too: the list has it under the new one. */
    @Test
    void aRepositoryListedUnderAnotherAddressIsNotListedTwice() {
        theTokenLists(CodeRepo.RepoType.GITLAB, Flux.just(project(12, "group/new-name")));
        askedForOne(CodeRepo.RepoType.GITLAB, "group/old-name", Mono.just(project(12, "group/new-name")));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://gitlab.com/group/old-name", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.OK, found.status());
        assertEquals(12L, found.pasted());
        assertEquals(List.of("group/new-name"), found.repositories().stream().map(RemoteRepository::path).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://github.com/owner/app%0Aforged", "https://github.com/../..", "https://github.com/owner/%7Bapp%7D"})
    void anAddressThatCanNameNoRepositoryIsNotSentToTheProvider(String url) {
        theTokenLists(CodeRepo.RepoType.GITHUB, Flux.just(remote(CodeRepo.RepoType.GITHUB, 11, "me/mine")));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, url, TOKEN, null), asManager());

        assertEquals(DiscoverStatus.REPOSITORY_NOT_FOUND, found.status());
        verify(gitHubApiClientService, never()).getProjectInfo(anyString(), anyString(), anyString());
    }

    @Test
    void aProviderThatFailsToAnswerForOneRepositoryIsNotBlamedOnTheToken() {
        theTokenLists(CodeRepo.RepoType.GITHUB, Flux.just(remote(CodeRepo.RepoType.GITHUB, 11, "me/mine")));
        askedForOne(CodeRepo.RepoType.GITHUB, "owner/public-app", Mono.error(refusal(502)));

        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://github.com/owner/public-app", TOKEN, null), asManager());

        assertEquals(DiscoverStatus.UNREACHABLE, found.status());
        assertEquals("https://github.com", found.instanceUrl());
    }

    @Test
    void aRejectedTokenIsReported() {
        when(gitLabApiClientService.fetchMemberProjects(anyString(), anyString()))
                .thenReturn(Flux.error(WebClientResponseException.create(401, "Unauthorized", null, null, null)));

        DiscoverResponse found = controller.discover(new DiscoverRequest(CodeRepo.RepoType.GITLAB, "https://git.example.com", "bad", null), asAdmin());

        assertEquals(DiscoverStatus.TOKEN_REJECTED, found.status());
        assertEquals("https://git.example.com", found.instanceUrl());
    }

    @Test
    void anUnknownHostAsksForTheProvider() {
        DiscoverResponse found = controller.discover(new DiscoverRequest(null, "https://git.example.com/a/b", TOKEN, null), asAdmin());

        assertEquals(DiscoverStatus.PROVIDER_UNKNOWN, found.status());
        assertEquals(DiscoverStatus.INVALID_URL,
                controller.discover(new DiscoverRequest(null, "ftp://example.com", TOKEN, null), asAdmin()).status());
    }

    @Test
    void onlyManagersAddRepositoriesAndOnlyToTheirTeams() {
        assertThrows(AccessDeniedException.class,
                () -> controller.discover(new DiscoverRequest(null, "https://gitlab.com", TOKEN, null), asUser()));

        ResponseStatusException otherTeam = assertThrows(ResponseStatusException.class,
                () -> controller.importRepositories(request(OTHER_TEAM, item(21, "group/a")), asManager()));
        assertEquals(HttpStatus.NOT_FOUND, otherTeam.getStatusCode());

        assertThrows(AccessDeniedException.class, () -> controller.importRepositories(request(3L, item(21, "group/a")), asUser()));
    }

    @Test
    void savedConnectionsAreForAdministratorsOnly() {
        ResponseStatusException hidden = assertThrows(ResponseStatusException.class,
                () -> controller.discover(new DiscoverRequest(null, null, null, 1L), asManager()));

        assertEquals(HttpStatus.NOT_FOUND, hidden.getStatusCode());
    }

    @Test
    void eachRepositoryGetsItsOwnResult() {
        when(createCodeRepoService.createCodeRepo(any(CreateCodeRepoRequestDto.class), any())).thenAnswer(call -> {
            CreateCodeRepoRequestDto dto = call.getArgument(0);
            return switch (dto.getName()) {
                case "group/created" -> Mono.fromRunnable(() -> jdbcTemplate.update("""
                        INSERT INTO coderepo (name, repourl, access_token, team_id, default_branch_id, remote_id, sca_uuid, type)
                        SELECT 'created', 'https://gitlab.com/group/created', access_token, ?, default_branch_id, 31, gen_random_uuid()::text, 'GITLAB'
                          FROM coderepo WHERE id = 1
                        """, dto.getTeam()));
                case "group/existing" -> Mono.error(new RuntimeException("Failed to create code repo",
                        new IllegalArgumentException("Repository already exists.")));
                default -> Mono.error(new RuntimeException("Failed to fetch project info: HTTP 401 from https://gitlab.com"));
            };
        });

        List<ImportResult> results = controller.importRepositories(request(MANAGERS_TEAM,
                item(31, "group/created"), item(32, "group/existing"), item(33, "group/forbidden")), asManager());

        assertEquals(List.of(ImportStatus.CREATED, ImportStatus.EXISTS, ImportStatus.FAILED), results.stream().map(ImportResult::status).toList());
        Long created = results.get(0).repositoryId();
        assertNotNull(created);
        assertEquals(Criticality.HIGH, codeRepoRepository.findById(created).orElseThrow().getCriticality());
        assertEquals(MANAGERS_TEAM, jdbcTemplate.queryForObject("SELECT team_id FROM coderepo WHERE id = ?", Long.class, created));
        assertTrue(results.get(2).message().contains("token"));
    }

    @Test
    void urlsAreReadPerProvider() {
        assertEquals("group/sub/app", RepositoryImportService.repositoryPath(URI.create("https://gitlab.example.com/group/sub/app/-/merge_requests"), CodeRepo.RepoType.GITLAB));
        assertNull(RepositoryImportService.repositoryPath(URI.create("https://gitlab.example.com/"), CodeRepo.RepoType.GITLAB));
        assertEquals("owner/app", RepositoryImportService.repositoryPath(URI.create("https://github.com/owner/app/tree/main"), CodeRepo.RepoType.GITHUB));
        assertEquals("KEY/app", RepositoryImportService.repositoryPath(URI.create("https://git.corp/bitbucket/projects/KEY/repos/app/browse"), CodeRepo.RepoType.BITBUCKET));
        assertEquals("key/app", RepositoryImportService.repositoryPath(URI.create("https://git.corp/scm/key/app.git"), CodeRepo.RepoType.BITBUCKET));
        assertEquals("https://git.corp/bitbucket", RepositoryImportService.instanceUrl(URI.create("https://git.corp/bitbucket/projects/KEY/repos/app"), CodeRepo.RepoType.BITBUCKET));
        assertEquals("https://github.com", RepositoryImportService.instanceUrl(URI.create("https://api.github.com"), CodeRepo.RepoType.GITHUB));
        assertEquals(CodeRepo.RepoType.BITBUCKET, RepositoryImportService.byHostName("bitbucket.org"));
    }

    @AfterEach
    void logOut() {
        SecurityContextHolder.clearContext();
    }

    private static Principal asAdmin() {
        return logIn("admin", "ADMIN", "TEAM_MANAGER", "USER");
    }

    private static Principal asManager() {
        return logIn("manager", "TEAM_MANAGER", "USER");
    }

    private static Principal asUser() {
        return logIn("user", "USER");
    }

    private static Principal logIn(String name, String... authorities) {
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(name, "n/a",
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    private static ImportRequest request(long teamId, ImportItem... items) {
        return new ImportRequest(CodeRepo.RepoType.GITLAB, "https://gitlab.com", TOKEN, null, teamId, Criticality.HIGH, List.of(items));
    }

    private static ImportItem item(long remoteId, String path) {
        return new ImportItem(remoteId, path, "https://gitlab.com/" + path);
    }

    private void theTokenLists(CodeRepo.RepoType provider, Flux<?> listed) {
        String host = HOSTS.get(provider);
        switch (provider) {
            case GITLAB -> doReturn(listed).when(gitLabApiClientService).fetchMemberProjects(host, TOKEN);
            case GITHUB -> doReturn(listed).when(gitHubApiClientService).fetchAllRepositories(host, TOKEN);
            case GITEA -> doReturn(listed).when(giteaApiClientService).fetchAllRepositories(host, TOKEN);
            case BITBUCKET -> doReturn(listed).when(bitbucketApiClientService).fetchAllRepositories(host, TOKEN);
        }
    }

    /** What the provider answers when asked for the one repository at a path. */
    private void askedForOne(CodeRepo.RepoType provider, String path, Mono<?> answer) {
        String host = HOSTS.get(provider);
        switch (provider) {
            case GITLAB -> doReturn(answer).when(gitLabApiClientService).getProjectInfoByPath(path, host, TOKEN);
            case GITHUB -> doReturn(answer).when(gitHubApiClientService).getProjectInfo(path, host, TOKEN);
            case GITEA -> doReturn(answer).when(giteaApiClientService).getProjectInfo(path, host, TOKEN);
            case BITBUCKET -> doReturn(answer).when(bitbucketApiClientService).getProjectInfo(path, host, TOKEN);
        }
    }

    /** The error the clients raise when the provider answers with a status other than success. */
    private static RuntimeException refusal(int status) {
        return new RuntimeException("Failed to fetch project info: HTTP " + status + " from https://provider.example/api [hint]. Response: <empty>");
    }

    /** A repository as the provider's client returns it. */
    private static Object remote(CodeRepo.RepoType provider, int id, String path) {
        String webUrl = HOSTS.get(provider) + "/" + path;
        switch (provider) {
            case GITHUB -> {
                ImportCodeRepoGitHubResponseDto repository = new ImportCodeRepoGitHubResponseDto();
                repository.setId(id);
                repository.setPathWithNamespace(path);
                repository.setWebUrl(webUrl);
                repository.setDefaultBranch("main");
                return repository;
            }
            case GITEA -> {
                ImportCodeRepoGiteaResponseDto repository = new ImportCodeRepoGiteaResponseDto();
                repository.setId(id);
                repository.setPathWithNamespace(path);
                repository.setWebUrl(webUrl);
                repository.setDefaultBranch("main");
                return repository;
            }
            case BITBUCKET -> {
                ImportCodeRepoBitbucketResponseDto repository = new ImportCodeRepoBitbucketResponseDto();
                ImportCodeRepoBitbucketResponseDto.HrefDto html = new ImportCodeRepoBitbucketResponseDto.HrefDto();
                html.setHref(webUrl);
                ImportCodeRepoBitbucketResponseDto.LinksDto links = new ImportCodeRepoBitbucketResponseDto.LinksDto();
                links.setHtml(html);
                repository.setUuid("{" + id + "}");
                repository.setFullName(path);
                repository.setLinks(links);
                return repository;
            }
            default -> {
                return project(id, path);
            }
        }
    }

    private static ImportCodeRepoResponseDto project(int id, String path) {
        ImportCodeRepoResponseDto project = new ImportCodeRepoResponseDto();
        project.setId(id);
        project.setPathWithNamespace(path);
        project.setWebUrl("https://gitlab.com/" + path);
        project.setDefaultBranch("main");
        return project;
    }
}
