import { Injectable } from '@angular/core';
import { forkJoin, map, Observable } from 'rxjs';
import { AssetType, StatsFilter } from '../model/stats-v2.models';
import { StatsV2Service } from './StatsV2Service';

/** The numbers a repository, team or cloud subscription page shows about its findings. */
export interface AssetStats {
  /** Days of the backlog chart. */
  days: string[];
  /** Open findings per source on each of those days, from the daily snapshot. */
  bySource: Record<string, number[]>;
  open: number;
  /** Findings fixed in the last three years that are still fixed. */
  fixed: number;
  /** Findings suppressed in the last three years that are still suppressed. */
  suppressed: number;
  /** Mean days to fix, of the findings fixed in the last three years. */
  mttrDays: number | null;
}

const TREND_DAYS = 30;
/** Just inside the three years the statistics accept. */
const SUMMARY_DAYS = 3 * 365;

/** Reads those numbers from /api/v2/stats, limited like every statistic to what the user may see. */
@Injectable({
  providedIn: 'root'
})
export class AssetStatsService {

  constructor(private statsService: StatsV2Service) {}

  /**
   * @param scope    the repository, subscription or team, as filter fields
   * @param assets   kinds of assets whose backlog the chart sums; the headline numbers come from the first
   */
  load(scope: Partial<StatsFilter>, assets: AssetType[] = ['CODE']): Observable<AssetStats> {
    const trends = assets.map(assetType =>
      this.statsService.trend(this.filter(scope, assetType, TREND_DAYS), 'BACKLOG', 'SOURCE'));
    return forkJoin({
      trends: forkJoin(trends),
      overview: this.statsService.overview(this.filter(scope, assets[0], SUMMARY_DAYS))
    }).pipe(map(({ trends, overview }) => {
      const days = [...new Set(trends.flatMap(trend => trend.points.map(point => point.bucket)))].sort();
      const bySource: Record<string, number[]> = {};
      for (const trend of trends) {
        for (const point of trend.points) {
          const index = days.indexOf(point.bucket);
          for (const [source, value] of Object.entries(point.values)) {
            bySource[source] ??= days.map(() => 0);
            bySource[source][index] += value;
          }
        }
      }
      return {
        days,
        bySource,
        open: overview.open.total,
        fixed: overview.current.fixed,
        suppressed: overview.current.suppressed,
        mttrDays: overview.current.mttrDays
      };
    }));
  }

  private filter(scope: Partial<StatsFilter>, assetType: AssetType, days: number): StatsFilter {
    const to = new Date();
    const from = new Date();
    from.setDate(to.getDate() - (days - 1));
    return {
      from: isoDay(from),
      to: isoDay(to),
      teamIds: [],
      repoIds: [],
      branch: 'DEFAULT',
      sources: [],
      severities: [],
      exploitableOnly: false,
      subscriptionIds: [],
      criticalities: [],
      ...scope,
      assetType
    };
  }
}

function isoDay(date: Date): string {
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}
