import { Criticality } from './stats-v2.models';

export type GitProvider = 'GITLAB' | 'GITHUB' | 'GITEA' | 'BITBUCKET';

export type DiscoverStatus = 'OK' | 'PROVIDER_UNKNOWN' | 'TOKEN_REJECTED' | 'REPOSITORY_NOT_FOUND' | 'UNREACHABLE' | 'INVALID_URL';

/** Either a URL with a token, or a saved provider connection (administrators). */
export interface DiscoverRequest {
  provider: GitProvider | null;
  url: string | null;
  token: string | null;
  providerId: number | null;
}

export interface RemoteRepository {
  remoteId: number;
  path: string;
  webUrl: string;
  defaultBranch: string | null;
  archived: boolean;
  alreadyAdded: boolean;
}

export interface DiscoverResponse {
  status: DiscoverStatus;
  provider: GitProvider | null;
  instanceUrl: string | null;
  /** The remote id of the repository the URL pointed at. */
  pasted: number | null;
  repositories: RemoteRepository[];
  truncated: boolean;
}

export interface ImportItem {
  remoteId: number;
  path: string;
  webUrl: string;
}

export interface ImportRequest {
  provider: GitProvider;
  instanceUrl: string | null;
  token: string | null;
  providerId: number | null;
  teamId: number;
  criticality: Criticality;
  repositories: ImportItem[];
}

export type ImportStatus = 'CREATED' | 'EXISTS' | 'FAILED';

export interface ImportResult {
  path: string;
  status: ImportStatus;
  repositoryId: number | null;
  message: string | null;
}

/** A saved provider connection, as the Repository Providers tab lists it. */
export interface SavedProvider {
  id: number;
  providerType: GitProvider;
  apiUrl: string;
  defaultTeamName: string;
  syncedRepoCount: number | null;
  /** Hours between automatic syncs. 0 means the connection is not synced on a schedule. */
  syncIntervalHours?: number;
}
