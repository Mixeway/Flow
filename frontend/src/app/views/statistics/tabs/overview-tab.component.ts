import { Component, DestroyRef, EventEmitter, Input, OnChanges, Output, SimpleChanges } from '@angular/core';
import { NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, forkJoin, Observable, of, Subject, switchMap } from 'rxjs';
import type { ChartData, ChartOptions } from 'chart.js';
import {
  BreakdownRow,
  BreakdownSort,
  Criticality,
  DrillDown,
  FindingsMetric,
  Overview,
  ShiftLeft,
  StatsFilter,
  Trend,
  TrendGroupBy
} from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { barOptions, lineOptions, StatsTheme } from '../stats-theme';
import { flowColumns, trendLines } from '../stats-charts';
import { formatDate } from '../stats-format';
import { withAsset } from '../stats-filters';
import { canSetCriticality, changeCriticality } from '../stats-criticality';
import { CriticalityService } from '../../../service/CriticalityService';
import { StatTileComponent } from '../components/stat-tile.component';
import { ChartCardComponent } from '../components/chart-card.component';
import { BarPart, SegmentedBarComponent } from '../components/segmented-bar.component';
import { RankingTableComponent } from '../components/ranking-table.component';

interface OverviewData {
  overview: Overview;
  backlog: Trend | null;
  introduced: Trend;
  fixed: Trend;
  suppressed: Trend;
  riskiest: BreakdownRow[];
  shiftLeft: ShiftLeft | null;
}

/** Where things stand and how the period went: headline numbers, the backlog over time, and the riskiest repositories. */
@Component({
  selector: 'app-stats-overview-tab',
  standalone: true,
  imports: [NgIf, FormsModule, StatTileComponent, ChartCardComponent, SegmentedBarComponent, RankingTableComponent],
  templateUrl: './overview-tab.component.html'
})
export class OverviewTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;
  @Output() drill = new EventEmitter<DrillDown>();
  @Output() narrow = new EventEmitter<Partial<StatsFilter>>();

  data: OverviewData | null = null;
  loading = false;
  error = '';
  backlogGroup: TrendGroupBy = 'SEVERITY';
  riskSort: BreakdownSort = 'RISK';

  backlogChart: ChartData<'line'> | null = null;
  flowChart: ChartData<'bar'> | null = null;
  lineChartOptions: ChartOptions<'line'> = {};
  barChartOptions: ChartOptions<'bar'> = {};

  private readonly load$ = new Subject<void>();

  readonly mayChangeCriticality = canSetCriticality();

  constructor(private statsService: StatsV2Service, private criticalityService: CriticalityService, destroyRef: DestroyRef) {
    this.load$.pipe(
      switchMap(() => this.fetch()),
      takeUntilDestroyed(destroyRef)
    ).subscribe(result => {
      this.loading = false;
      if (result) {
        this.error = '';
        this.data = result;
        this.buildCharts();
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['filter']) {
      this.reload();
    } else if (changes['theme']) {
      this.buildCharts();
    }
  }

  reload(): void {
    this.loading = true;
    this.load$.next();
  }

  private fetch(): Observable<OverviewData | null> {
    const filter = this.filter;
    // The backlog history holds default branches only; the server refuses it for every branch.
    const backlog = filter.branch === 'DEFAULT'
      ? this.statsService.trend(filter, 'BACKLOG', this.backlogGroup) : of(null);
    return forkJoin({
      overview: this.statsService.overview(filter),
      backlog,
      introduced: this.statsService.trend(filter, 'INTRODUCED', 'NONE'),
      fixed: this.statsService.trend(filter, 'FIXED', 'NONE'),
      suppressed: this.statsService.trend(filter, 'SUPPRESSED', 'NONE'),
      riskiest: this.statsService.breakdown(filter, 'REPOSITORY', this.riskSort, 10),
      // Cloud findings have no branches.
      shiftLeft: filter.assetType === 'CODE' ? this.statsService.shiftLeft(filter) : of(null)
    }).pipe(catchError(error => {
      this.error = error?.status === 404
        ? 'The chosen team or repository is not available to you.'
        : 'The statistics could not be loaded.';
      return of(null);
    }));
  }

  private buildCharts(): void {
    if (!this.data || !this.theme) {
      return;
    }
    this.lineChartOptions = lineOptions(this.theme);
    this.barChartOptions = barOptions(this.theme);
    this.backlogChart = this.data.backlog ? trendLines(this.data.backlog, this.theme) : null;
    this.flowChart = flowColumns(this.data.introduced, this.data.fixed, this.data.suppressed, this.theme);
  }

  changeBacklogGroup(group: TrendGroupBy): void {
    this.backlogGroup = group;
    this.reload();
  }

  changeRiskSort(sort: BreakdownSort): void {
    this.riskSort = sort;
    this.reload();
  }

  get periodLabel(): string {
    const overview = this.data?.overview;
    return overview ? `${formatDate(overview.from)} – ${formatDate(overview.to)}` : '';
  }

  get previousLabel(): string {
    const overview = this.data?.overview;
    return overview ? `vs ${formatDate(overview.previousFrom)} – ${formatDate(overview.previousTo)}` : '';
  }

  get startLabel(): string {
    return this.data ? `since ${formatDate(this.data.overview.from)}` : '';
  }

  get criticalAndHigh(): number {
    const bySeverity = this.data?.overview.open.bySeverity ?? {};
    return (bySeverity['CRITICAL'] ?? 0) + (bySeverity['HIGH'] ?? 0);
  }

  get severityParts(): BarPart[] {
    const bySeverity = this.data?.overview.open.bySeverity ?? {};
    return (['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'] as const).map(severity => ({
      label: severity.charAt(0) + severity.slice(1).toLowerCase(),
      value: bySeverity[severity] ?? 0,
      color: this.theme.severity[severity]
    }));
  }

  get backlogNote(): string {
    const until = this.data?.backlog?.backfilledUntil;
    return until ? `Until ${formatDate(until)} the history is rebuilt from the older statistics, which knew the counts only.` : '';
  }

  open(title: string, metric: FindingsMetric, change: Partial<StatsFilter> = {}): void {
    this.drill.emit({ title, metric, filter: { ...this.filter, ...change } });
  }

  openRepository(event: { row: BreakdownRow; metric: FindingsMetric }): void {
    this.drill.emit({ title: `${event.row.label}: ${titleOf(event.metric)}`, metric: event.metric,
      filter: withAsset(this.filter, Number(event.row.key)) });
  }

  setCriticality(row: BreakdownRow, criticality: Criticality): void {
    changeCriticality(this.criticalityService, this.filter, Number(row.key), criticality).subscribe({
      next: () => this.reload(),
      error: () => this.error = `You may not change the criticality of ${row.label}.`
    });
  }

  /** Findings of feature branches: fixed before the merge, still open there, suppressed there, or merged. */
  get shiftLeftParts(): BarPart[] {
    const s = this.data?.shiftLeft;
    if (!s) {
      return [];
    }
    const slots = this.theme.categorical;
    return [
      { label: 'Fixed before the merge', value: s.fixedBeforeMerge, color: slots[2] },
      { label: 'Still open on the branch', value: s.openOnBranch, color: slots[0] },
      { label: 'Suppressed on the branch', value: s.suppressedOnBranch, color: this.theme.textMuted },
      { label: 'Reached the default branch', value: s.reachedDefault, color: slots[1] }
    ];
  }

  focusRepository(row: BreakdownRow): void {
    const focused = withAsset(this.filter, Number(row.key));
    this.narrow.emit({ repoIds: focused.repoIds, subscriptionIds: focused.subscriptionIds });
  }
}

export function titleOf(metric: FindingsMetric): string {
  switch (metric) {
    case 'OPEN': return 'open findings';
    case 'EXPLOITABLE': return 'exploitable open findings';
    case 'BREACHED': return 'open findings past their SLA';
    case 'AT_RISK': return 'open findings close to their SLA';
    case 'INTRODUCED': return 'findings first found in the period';
    case 'FIXED': return 'findings fixed in the period';
    case 'SUPPRESSED': return 'findings suppressed in the period';
  }
}
