import { Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import {environment} from "../../environments/environment";

export type InactiveTokenStatus = 'UNAUTHORIZED' | 'NOT_FOUND' | 'UNREACHABLE';

export type SastLlmPhase = 'IDLE' | 'QUEUED' | 'PREPARING' | 'ANALYZING';

export type LlmSource = 'SAST' | 'SECRETS';

export interface SastLlmProgressView {
    phase: SastLlmPhase;
    analyzed: number;
    total: number;
}

export interface InactiveTokenRepo {
    id: number;
    name: string;
    repoUrl: string;
    type: string;
    status: InactiveTokenStatus;
}

export interface InactiveTokenTeam {
    teamId: number;
    teamName: string;
    repositories: InactiveTokenRepo[];
}

export interface InactiveTokenReport {
    checkedRepositories: number;
    inactiveRepositories: number;
    unverifiedRepositories: number;
    teams: InactiveTokenTeam[];
}

export type InactiveTokenCheckState = 'IDLE' | 'RUNNING' | 'DONE' | 'FAILED';

export interface InactiveTokenCheckStatus {
    state: InactiveTokenCheckState;
    requestedBy: string | null;
    startedAt: string | null;
    finishedAt: string | null;
    checkedRepositories: number;
    totalRepositories: number;
    report: InactiveTokenReport | null;
}


@Injectable({
    providedIn: 'root'
})
export class RepoService {
    private loginUrl = environment.backendUrl;

    constructor(private http: HttpClient) {}

    getRepo(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id,{ withCredentials: true });
    }
    getSastLlmProgress(id: number): Observable<{ active: boolean; phase: SastLlmPhase; analyzed: number; total: number }> {
        return this.getLlmProgress(id, 'SAST');
    }
    getLlmProgress(id: number, source: LlmSource): Observable<{ active: boolean; phase: SastLlmPhase; analyzed: number; total: number }> {
        return this.http.get<{ active: boolean; phase: SastLlmPhase; analyzed: number; total: number }>(
            this.loginUrl + '/api/v1/coderepo/' + id + '/llm-progress?source=' + source,
            { withCredentials: true }
        );
    }
    getRepos(): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo',{ withCredentials: true });
    }
    getReposByTeam(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/team/' + id,{ withCredentials: true });
    }
    getSourceStats(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/source_stats',{ withCredentials: true });
    }
    getFindingStats(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/finding_stats',{ withCredentials: true });
    }
    getFindingsDefBranch(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/findings',{ withCredentials: true });
    }
    getFinding(id: number, finding: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/finding/' + finding,{ withCredentials: true });
    }
    supressFinding(id: number, finding: number, reason: string, days?: number | null): Observable<any> {
        let url = this.loginUrl + '/api/v1/coderepo/' + id + '/supress/' + finding + '/reason/' + reason;
        if (days != null) {
            url += '?days=' + days;
        }
        return this.http.get<any>(url,{ withCredentials: true });
    }
    reActivateFinding(id: number, finding: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/reactivate/' + finding
            ,{ withCredentials: true });
    }
    getFindingsBranch(id: number, branch: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/findings/branch/' + branch,{ withCredentials: true });
    }
    runScan(id: number): Observable<any> {
        return this.http.get<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/run',{ withCredentials: true });
    }

    getRemoteBranches(id: number): Observable<string[]> {
        return this.http.get<string[]>(this.loginUrl + '/api/v1/coderepo/' + id + '/git-branches', { withCredentials: true });
    }

    runLlmEvaluation(id: number, source: 'SAST' | 'SECRETS'): Observable<any> {
        return this.http.post<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/evaluate-llm', { source }, { withCredentials: true });
    }

    runScanForBranch(id: number, branchName: string): Observable<any> {
        return this.http.post<any>(this.loginUrl + '/api/v1/coderepo/' + id + '/run/branch', { branchName }, { withCredentials: true });
    }

    /**
     * Upload a CycloneDX JSON SBOM; backend runs SCA (Grype) only and associates results with the given branch (or default).
     */
    uploadSbomScan(id: number, file: File, branch?: string): Observable<any> {
        const formData = new FormData();
        formData.append('file', file);
        let url = `${this.loginUrl}/api/v1/coderepo/${id}/scan/sbom`;
        if (branch && branch.trim()) {
            url += `?branch=${encodeURIComponent(branch.trim())}`;
        }
        return this.http.post<any>(url, formData, { withCredentials: true });
    }

    suppressMultipleFindings(number: number, selectedFindings: number[]) {
        return this.http.post<any>(this.loginUrl + '/api/v1/coderepo/' + number+ '/supress', selectedFindings,{ withCredentials: true });

    }
    addComment(repoId: number, findingId: number, message: string): Observable<any> {
        return this.http.post(`${this.loginUrl}/api/v1/coderepo/${repoId}/finding/${findingId}/comment`,
            { message: message },
            { withCredentials: true }
        );
    }
    changeTeam(repoId: number, newTeamId: number): Observable<any> {
        return this.http.put<any>(
            `${this.loginUrl}/api/v1/coderepo/${repoId}/team`,
            { newTeamId },
            { withCredentials: true }
        );
    }
    changeAccessToken(repoId: number, accessToken: string): Observable<any> {
        return this.http.post<any>(
            `${this.loginUrl}/api/v1/coderepo/${repoId}/change-token`,
            { accessToken },
            { withCredentials: true }
        );
    }
    rename(repoId: number, newName: string) {
        return this.http.put<any>(
            `${this.loginUrl}/api/v1/coderepo/${repoId}/rename`,
            { newName },
            { withCredentials: true }
        );
    }
    deleteRepo(repoId: number): Observable<any> {
        return this.http.delete<any>(
            `${this.loginUrl}/api/v1/coderepo/${repoId}`,
            { withCredentials: true }
        );
    }
    startInactiveTokenCheck(): Observable<InactiveTokenCheckStatus> {
        return this.http.post<InactiveTokenCheckStatus>(
            `${this.loginUrl}/api/v1/coderepo/admin/inactive-tokens/check`,
            {},
            { withCredentials: true }
        );
    }
    getInactiveTokenCheckStatus(): Observable<InactiveTokenCheckStatus> {
        return this.http.get<InactiveTokenCheckStatus>(
            `${this.loginUrl}/api/v1/coderepo/admin/inactive-tokens/status`,
            { withCredentials: true }
        );
    }
    changeAccessTokenForRepos(repoIds: number[], accessToken: string): Observable<any> {
        return this.http.post<any>(
            `${this.loginUrl}/api/v1/coderepo/bulk/change-token`,
            { repositoryIds: repoIds, accessToken },
            { withCredentials: true }
        );
    }
    deleteRepos(repoIds: number[]): Observable<any> {
        return this.http.post<any>(
            `${this.loginUrl}/api/v1/coderepo/bulk/delete`,
            { repositoryIds: repoIds },
            { withCredentials: true }
        );
    }
}
