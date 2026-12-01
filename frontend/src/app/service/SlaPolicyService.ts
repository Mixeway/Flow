import { Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import { SlaPolicies, SlaRule } from '../model/stats-v2.models';

/** Client of /api/v2/sla-policy. The server decides who may change which SLA. */
@Injectable({
  providedIn: 'root'
})
export class SlaPolicyService {
  private readonly baseUrl = environment.backendUrl + '/api/v2/sla-policy';

  constructor(private http: HttpClient) {}

  policies(): Observable<SlaPolicies> {
    return this.http.get<SlaPolicies>(this.baseUrl, { withCredentials: true });
  }

  replaceGlobal(rules: SlaRule[]): Observable<void> {
    return this.http.put<void>(`${this.baseUrl}/global`, rules, { withCredentials: true });
  }

  /** No rules leave the team on the global SLA. */
  replaceForTeam(teamId: number, rules: SlaRule[]): Observable<void> {
    return this.http.put<void>(`${this.baseUrl}/teams/${teamId}`, rules, { withCredentials: true });
  }
}
