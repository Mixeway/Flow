package io.mixeway.mixewayflowapi.api.repositoryimport;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Criticality;

import java.util.List;

/** What the add-repositories wizard sends and gets back. */
public final class RepositoryImportDtos {

    private RepositoryImportDtos() {
    }

    /**
     * Where to look for repositories: a saved provider connection, or a URL with a token. The URL may be the
     * instance (https://gitlab.example.com) or one repository on it; the provider is recognised from it when left out.
     */
    public record DiscoverRequest(CodeRepo.RepoType provider, String url, String token, Long providerId) {
    }

    public enum DiscoverStatus {
        /** The token works: the repositories it lists follow, and with them the pasted one when the token reads it. */
        OK,
        /** The URL does not tell which provider it is; ask for it. */
        PROVIDER_UNKNOWN,
        /** The provider rejected the token. */
        TOKEN_REJECTED,
        /** The token works, but the provider, asked for the pasted repository, does not let the token read it. */
        REPOSITORY_NOT_FOUND,
        /** The provider did not answer, or answered with something other than repositories. */
        UNREACHABLE,
        /** The URL is not an http(s) URL. */
        INVALID_URL
    }

    public record RemoteRepository(long remoteId, String path, String webUrl, String defaultBranch, boolean archived,
                                   boolean alreadyAdded) {
    }

    /**
     * @param instanceUrl   where the provider lives, to be sent back with the import
     * @param pasted        the remote id of the repository the URL pointed at, if it pointed at one; that repository
     *                      is among {@code repositories} also when the provider's list leaves it out
     * @param truncated     the provider has more repositories than are listed
     */
    public record DiscoverResponse(DiscoverStatus status, CodeRepo.RepoType provider, String instanceUrl, Long pasted,
                                   List<RemoteRepository> repositories, boolean truncated) {

        static DiscoverResponse failed(DiscoverStatus status, CodeRepo.RepoType provider, String instanceUrl) {
            return new DiscoverResponse(status, provider, instanceUrl, null, List.of(), false);
        }
    }

    public record ImportItem(long remoteId, String path, String webUrl) {
    }

    /** Repositories of one provider to add to one team. Either a token or a saved provider connection. */
    public record ImportRequest(CodeRepo.RepoType provider, String instanceUrl, String token, Long providerId,
                                Long teamId, Criticality criticality, List<ImportItem> repositories) {
    }

    public enum ImportStatus {
        CREATED, EXISTS, FAILED
    }

    public record ImportResult(String path, ImportStatus status, Long repositoryId, String message) {
    }
}
