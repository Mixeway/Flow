import { Injectable } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import {
  AiTriage,
  Aging,
  BreakdownDimension,
  BreakdownRow,
  BreakdownSort,
  Coverage,
  DrillDown,
  FilterOptions,
  FindingsMetric,
  FindingsPage,
  Overview,
  Remediation,
  ShiftLeft,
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

  findings(drill: DrillDown, page: number, size: number): Observable<FindingsPage> {
    return this.get<FindingsPage>('findings', drill.filter, { ...this.narrowing(drill), page, size });
  }

  coverage(filter: StatsFilter, limit = 20): Observable<Coverage> {
    return this.get<Coverage>('coverage', filter, { limit });
  }

  shiftLeft(filter: StatsFilter): Observable<ShiftLeft> {
    return this.get<ShiftLeft>('shift-left', filter);
  }

  aiTriage(filter: StatsFilter): Observable<AiTriage> {
    return this.get<AiTriage>('ai-triage', filter);
  }

  /** The findings of a drill-down, every page at once, as a CSV file. */
  findingsCsv(drill: DrillDown): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/findings.csv`,
      { params: this.params(drill.filter, this.narrowing(drill)), withCredentials: true, responseType: 'blob' });
  }

  breakdownCsv(filter: StatsFilter, dimension: BreakdownDimension, sort: BreakdownSort): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/breakdown.csv`,
      { params: this.params(filter, { dimension, sort }), withCredentials: true, responseType: 'blob' });
  }

  private narrowing(drill: DrillDown): Record<string, string | number | undefined> {
    return { metric: drill.metric, vulnerabilityId: drill.vulnerabilityId, componentId: drill.componentId,
      cweId: drill.cweId, owaspCategory: drill.owaspCategory };
  }

  private get<T>(path: string, filter: StatsFilter, extra: Record<string, string | number | undefined> = {}): Observable<T> {
    return this.http.get<T>(`${this.baseUrl}/${path}`, { params: this.params(filter, extra), withCredentials: true });
  }

  private params(filter: StatsFilter, extra: Record<string, string | number | undefined> = {}): HttpParams {
    let params = new HttpParams()
      .set('from', filter.from)
      .set('to', filter.to)
      .set('branch', filter.branch)
      .set('exploitableOnly', String(filter.exploitableOnly))
      .set('assetType', filter.assetType);
    if (filter.subscriptionIds.length) {
      params = params.set('subscriptionIds', filter.subscriptionIds.join(','));
    }
    if (filter.criticalities.length) {
      params = params.set('criticalities', filter.criticalities.join(','));
    }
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
    return params;
  }
}
