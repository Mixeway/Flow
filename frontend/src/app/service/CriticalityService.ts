import { Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import { Criticality } from '../model/stats-v2.models';

/** Sets how much a repository or cloud subscription matters; the server lets only its team's managers do it. */
@Injectable({
  providedIn: 'root'
})
export class CriticalityService {
  private readonly baseUrl = environment.backendUrl + '/api/v2/criticality';

  constructor(private http: HttpClient) {}

  changeRepository(id: number, criticality: Criticality): Observable<void> {
    return this.http.put<void>(`${this.baseUrl}/repositories/${id}`, { criticality }, { withCredentials: true });
  }

  changeCloudSubscription(id: number, criticality: Criticality): Observable<void> {
    return this.http.put<void>(`${this.baseUrl}/cloud-subscriptions/${id}`, { criticality }, { withCredentials: true });
  }
}
