import { Injectable } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import { RepositoryPage, RepositoryQuery } from '../model/repository-list.models';
import { FindingDetails, RepositoryFinding } from '../model/repository-findings.models';

/** Client of GET /api/v2/repositories: the repositories the user may see, with their risk at a glance. */
@Injectable({
  providedIn: 'root'
})
export class RepositoryListService {
  private readonly baseUrl = environment.backendUrl + '/api/v2/repositories';

  constructor(private http: HttpClient) {}

  list(query: RepositoryQuery): Observable<RepositoryPage> {
    let params = new HttpParams()
      .set('sort', query.sort)
      .set('ascending', String(query.ascending))
      .set('page', String(query.page))
      .set('size', String(query.size));
    if (query.search.trim()) {
      params = params.set('search', query.search.trim());
    }
    if (query.teamIds.length) {
      params = params.set('teamIds', query.teamIds.join(','));
    }
    if (query.ids?.length) {
      params = params.set('ids', query.ids.join(','));
    }
    if (query.criticalities.length) {
      params = params.set('criticalities', query.criticalities.join(','));
    }
    if (query.attention.length) {
      params = params.set('attention', query.attention.join(','));
    }
    return this.http.get<RepositoryPage>(this.baseUrl, { params, withCredentials: true });
  }

  /** The findings of a branch of the repository, the highest priority first; the default branch when none is given. */
  findings(repoId: number, branchId?: number | null): Observable<RepositoryFinding[]> {
    let params = new HttpParams();
    if (branchId != null) {
      params = params.set('branchId', String(branchId));
    }
    return this.http.get<RepositoryFinding[]>(`${this.baseUrl}/${repoId}/findings`, { params, withCredentials: true });
  }

  /** One finding of the repository with what the details panel shows. */
  finding(repoId: number, findingId: number): Observable<FindingDetails> {
    return this.http.get<FindingDetails>(`${this.baseUrl}/${repoId}/findings/${findingId}`, { withCredentials: true });
  }

  /** Default-branch findings of a team's repositories, the highest priority first. */
  teamFindings(teamId: number): Observable<RepositoryFinding[]> {
    return this.http.get<RepositoryFinding[]>(`${environment.backendUrl}/api/v2/teams/${teamId}/findings`, { withCredentials: true });
  }

  teamFinding(teamId: number, findingId: number): Observable<FindingDetails> {
    return this.http.get<FindingDetails>(`${environment.backendUrl}/api/v2/teams/${teamId}/findings/${findingId}`, { withCredentials: true });
  }

  /** Scanner findings and issues of one cloud subscription, the highest priority first. */
  cloudFindings(subscriptionId: number): Observable<RepositoryFinding[]> {
    return this.http.get<RepositoryFinding[]>(`${environment.backendUrl}/api/v2/cloud-subscriptions/${subscriptionId}/findings`, { withCredentials: true });
  }

  cloudFinding(subscriptionId: number, findingId: number): Observable<FindingDetails> {
    return this.http.get<FindingDetails>(`${environment.backendUrl}/api/v2/cloud-subscriptions/${subscriptionId}/findings/${findingId}`, { withCredentials: true });
  }
}
