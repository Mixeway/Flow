import { Injectable } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import {
  Aging,
  BreakdownDimension,
  BreakdownRow,
  BreakdownSort,
  FilterOptions,
  FindingsMetric,
  FindingsPage,
  Overview,
  Remediation,
  Sla,
  StatsFilter,
  Trend,
  TrendGroupBy,
  TrendMetric
} from '../model/stats-v2.models';

/** Client of /api/v2/stats. Every call takes the same filter; the server limits it to what the user may see. */
@Injectable({
  providedIn: 'root'
})
export class StatsV2Service {
  private readonly baseUrl = environment.backendUrl + '/api/v2/stats';

  constructor(private http: HttpClient) {}

  filters(): Observable<FilterOptions> {
    return this.http.get<FilterOptions>(`${this.baseUrl}/filters`, { withCredentials: true });
  }

  overview(filter: StatsFilter): Observable<Overview> {
    return this.get<Overview>('overview', filter);
  }

  trend(filter: StatsFilter, metric: TrendMetric, groupBy: TrendGroupBy): Observable<Trend> {
    return this.get<Trend>('trend', filter, { metric, groupBy });
  }

  aging(filter: StatsFilter, limit = 10): Observable<Aging> {
    return this.get<Aging>('aging', filter, { limit });
  }

  remediation(filter: StatsFilter): Observable<Remediation> {
    return this.get<Remediation>('remediation', filter);
  }

  sla(filter: StatsFilter, limit = 20): Observable<Sla> {
    return this.get<Sla>('sla', filter, { limit });
  }

  breakdown(filter: StatsFilter, dimension: BreakdownDimension, sort: BreakdownSort, limit = 20): Observable<BreakdownRow[]> {
    return this.get<BreakdownRow[]>('breakdown', filter, { dimension, sort, limit });
  }

  findings(filter: StatsFilter, metric: FindingsMetric, page: number, size: number,
           vulnerabilityId?: number, componentId?: number): Observable<FindingsPage> {
    return this.get<FindingsPage>('findings', filter, { metric, page, size, vulnerabilityId, componentId });
  }

  private get<T>(path: string, filter: StatsFilter, extra: Record<string, string | number | undefined> = {}): Observable<T> {
    let params = new HttpParams()
      .set('from', filter.from)
      .set('to', filter.to)
      .set('branch', filter.branch)
      .set('exploitableOnly', String(filter.exploitableOnly));
    if (filter.teamIds.length) {
      params = params.set('teamIds', filter.teamIds.join(','));
    }
    if (filter.repoIds.length) {
      params = params.set('repoIds', filter.repoIds.join(','));
    }
    if (filter.sources.length) {
      params = params.set('sources', filter.sources.join(','));
    }
    if (filter.severities.length) {
      params = params.set('severities', filter.severities.join(','));
    }
    for (const [key, value] of Object.entries(extra)) {
      if (value !== undefined && value !== null) {
        params = params.set(key, String(value));
      }
    }
    return this.http.get<T>(`${this.baseUrl}/${path}`, { params, withCredentials: true });
  }
}
