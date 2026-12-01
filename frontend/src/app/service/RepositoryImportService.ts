import { Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import { DiscoverRequest, DiscoverResponse, ImportRequest, ImportResult } from '../model/repository-import.models';

/** The add-repositories wizard's calls: what a provider holds, and adding the chosen repositories to a team. */
@Injectable({ providedIn: 'root' })
export class RepositoryImportService {
  private readonly baseUrl = environment.backendUrl + '/api/v2/repositories';

  constructor(private http: HttpClient) {}

  discover(request: DiscoverRequest): Observable<DiscoverResponse> {
    return this.http.post<DiscoverResponse>(this.baseUrl + '/discover', request, { withCredentials: true });
  }

  import(request: ImportRequest): Observable<ImportResult[]> {
    return this.http.post<ImportResult[]>(this.baseUrl + '/import', request, { withCredentials: true });
  }
}
