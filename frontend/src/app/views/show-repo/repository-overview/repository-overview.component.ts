import { Component, DestroyRef, ElementRef, Input, OnChanges, OnInit } from '@angular/core';
import { NgClass, NgFor, NgIf } from '@angular/common';
import { RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, forkJoin, of, Subject, switchMap } from 'rxjs';
import type { ChartData, ChartOptions } from 'chart.js';
import { Overview, SEVERITIES, ShiftLeft, Sla, StatsFilter, Trend } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { barOptions, currentTheme, lineOptions, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { flowColumns, trendLines } from '../../statistics/stats-charts';
import { formatDate, formatPercent } from '../../statistics/stats-format';
import { isoDay } from '../../statistics/components/filter-bar.component';
import { StatTileComponent } from '../../statistics/components/stat-tile.component';
import { ChartCardComponent } from '../../statistics/components/chart-card.component';
import { BarPart, SegmentedBarComponent } from '../../statistics/components/segmented-bar.component';

interface OverviewData {
  overview: Overview;
  backlog: Trend;
  introduced: Trend;
  fixed: Trend;
  suppressed: Trend;
  sla: Sla;
  shiftLeft: ShiftLeft;
}

const PERIODS = [{ days: 30, label: '30 days' }, { days: 90, label: '90 days' }, { days: 365, label: '12 months' }];

/**
 * How one repository is doing over a period, from the same statistics as the Statistics page: what came in and
 * what was fixed, how fast, whether the SLA holds, and whether feature branches catch findings before the merge.
 * Default branch only, like the dashboard.
 */
@Component({
  selector: 'app-repository-overview',
  host: { style: 'display: block' },
  standalone: true,
  imports: [NgIf, NgFor, NgClass, RouterLink, StatTileComponent, ChartCardComponent, SegmentedBarComponent],
  template: `
    <div class="insights-ui repo-overview">
      <div class="repo-overview-head">
        <div class="segmented-control" role="group" aria-label="Period">
          <button type="button" *ngFor="let period of periods" [class.active]="days === period.days"
                  [attr.aria-pressed]="days === period.days" (click)="setPeriod(period.days)">{{ period.label }}</button>
        </div>
        <span class="muted small" *ngIf="data">{{ periodLabel }} · {{ scopeNote }}</span>
        <a class="kpi-strip-link" [routerLink]="['/stats']" [queryParams]="statsLink">Open in Statistics →</a>
      </div>

      <div class="stats-error" *ngIf="error">{{ error }}</div>
      <div class="stats-loading" *ngIf="loading && !data">Loading the statistics…</div>

      <ng-container *ngIf="data as d">
        <div class="stat-grid five">
          <app-stat-tile label="New findings" [value]="d.overview.current.introduced" [previous]="d.overview.previous.introduced"
                         goodWhen="down" [deltaLabel]="previousLabel"></app-stat-tile>
          <app-stat-tile label="Fixed" [value]="d.overview.current.fixed" [previous]="d.overview.previous.fixed"
                         goodWhen="up" [deltaLabel]="previousLabel"></app-stat-tile>
          <app-stat-tile label="Mean time to fix" format="days" [value]="d.overview.current.mttrDays"
                         [previous]="d.overview.previous.mttrDays" goodWhen="down" [deltaLabel]="previousLabel"></app-stat-tile>
          <app-stat-tile label="Fixed within SLA" format="percent" [value]="d.overview.current.slaCompliancePct"
                         [previous]="d.overview.previous.slaCompliancePct" goodWhen="up" [deltaLabel]="previousLabel"></app-stat-tile>
          <app-stat-tile label="Reopened" [value]="d.overview.current.reopened" [previous]="d.overview.previous.reopened"
                         goodWhen="down" [deltaLabel]="previousLabel"></app-stat-tile>
        </div>

        <div class="card-grid two">
          <app-chart-card title="Open findings" subtitle="At the end of each day, by severity" [data]="backlogChart"
                          [options]="lineChartOptions" emptyText="No history yet: it builds up from the first scan on."
                          categoryLabel="Day"></app-chart-card>
          <app-chart-card title="Found and resolved" subtitle="New, fixed and suppressed findings" type="bar"
                          [data]="flowChart" [options]="barChartOptions"
                          emptyText="Nothing was found, fixed or suppressed in this period."></app-chart-card>
        </div>

        <div class="card-grid two">
          <section class="stats-card">
            <header class="stats-card-header">
              <div>
                <h3>SLA of the open findings</h3>
                <p class="stats-card-subtitle">Within the SLA, at risk of missing it, or past it</p>
              </div>
            </header>
            <div class="sla-rows" *ngIf="slaRows.length; else noOpen">
              <div class="sla-row" *ngFor="let row of slaRows">
                <span class="severity-tag" [ngClass]="'severity-' + row.severity.toLowerCase()">{{ row.label }}</span>
                <app-segmented-bar [parts]="row.parts" [name]="row.label + ' findings by SLA status'"></app-segmented-bar>
                <span class="small sla-row-counts">
                  <span [class.breached]="row.breached > 0">{{ row.breached }} past</span> · {{ row.atRisk }} at risk · {{ row.within }} within
                </span>
              </div>
              <app-segmented-bar class="sla-legend" [parts]="slaLegend" [legend]="true" [legendOnly]="true"></app-segmented-bar>
            </div>
            <ng-template #noOpen><div class="stats-empty">No open findings, so nothing can miss its SLA.</div></ng-template>
          </section>

          <section class="stats-card" *ngIf="!subscriptionId">
            <header class="stats-card-header">
              <div>
                <h3>Caught before the merge</h3>
                <p class="stats-card-subtitle">Findings first found on feature branches in this period</p>
              </div>
            </header>
            <ng-container *ngIf="d.shiftLeft.found; else noBranches">
              <p class="shift-left-headline">
                <strong>{{ percent(d.shiftLeft.fixedBeforeMergePct) }}</strong> fixed before reaching the default branch
                <span class="muted">({{ d.shiftLeft.fixedBeforeMerge }} of {{ d.shiftLeft.found }})</span>
              </p>
              <app-segmented-bar [parts]="shiftLeftParts" [tall]="true" [legend]="true"
                                 name="Feature-branch findings"></app-segmented-bar>
            </ng-container>
            <ng-template #noBranches>
              <div class="stats-empty">No findings on feature branches in this period. Scan a branch to see what is caught before the merge.</div>
            </ng-template>
          </section>
        </div>
      </ng-container>
    </div>
  `
})
export class RepositoryOverviewComponent implements OnInit, OnChanges {
  @Input() repoId = 0;
  /** Set instead of repoId to show one team's repositories. */
  @Input() teamId = 0;
  /** Set instead of repoId to show one cloud subscription. */
  @Input() subscriptionId = 0;
  /** Changes when findings changed, so the numbers load again. */
  @Input() refresh = 0;

  readonly periods = PERIODS;
  days = 90;
  data: OverviewData | null = null;
  loading = false;
  error = '';
  theme: StatsTheme = currentTheme();
  backlogChart: ChartData<'line'> | null = null;
  flowChart: ChartData<'bar'> | null = null;
  lineChartOptions: ChartOptions<'line'> = {};
  barChartOptions: ChartOptions<'bar'> = {};

  private readonly load$ = new Subject<void>();

  /** Charts drawn while the tab is still hidden get no size, so they wait until the tab has a width. */
  private shown = false;

  constructor(private statsService: StatsV2Service, private destroyRef: DestroyRef, private host: ElementRef<HTMLElement>) {}

  ngOnInit(): void {
    this.load$.pipe(
      switchMap(() => {
        this.loading = true;
        const filter = this.filter();
        return forkJoin({
          overview: this.statsService.overview(filter),
          backlog: this.statsService.trend(filter, 'BACKLOG', 'SEVERITY'),
          introduced: this.statsService.trend(filter, 'INTRODUCED', 'NONE'),
          fixed: this.statsService.trend(filter, 'FIXED', 'NONE'),
          suppressed: this.statsService.trend(filter, 'SUPPRESSED', 'NONE'),
          sla: this.statsService.sla(filter, 1),
          shiftLeft: this.statsService.shiftLeft(filter)
        }).pipe(catchError(error => {
          const noun = this.subscriptionId > 0 ? 'subscription' : this.teamId > 0 ? 'team' : 'repository';
          this.error = error?.status === 404 ? `This ${noun} is not available to you.` : 'The statistics could not be loaded.';
          return of(null);
        }));
      }),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(result => {
      this.loading = false;
      if (result) {
        this.error = '';
        this.data = result;
        this.buildCharts();
      }
    });
    const stop = onThemeChange(() => {
      this.theme = currentTheme();
      this.buildCharts();
    });
    this.destroyRef.onDestroy(stop);
    const sizes = new ResizeObserver(entries => {
      const shown = entries.some(entry => entry.contentRect.width > 0);
      if (shown && !this.shown) {
        this.shown = true;
        this.buildCharts();
      }
      this.shown = shown;
    });
    sizes.observe(this.host.nativeElement);
    this.destroyRef.onDestroy(() => sizes.disconnect());
    this.load$.next();
  }

  ngOnChanges(): void {
    if (this.data) {
      this.load$.next();
    }
  }

  setPeriod(days: number): void {
    this.days = days;
    this.load$.next();
  }

  get scopeNote(): string {
    if (this.subscriptionId > 0) {
      return 'this subscription';
    }
    return this.teamId > 0 ? 'default branch of each repository' : 'default branch';
  }

  get statsLink(): Record<string, string | number> {
    if (this.subscriptionId > 0) {
      return { subscriptions: this.subscriptionId, asset: 'cloud' };
    }
    return this.teamId > 0 ? { teams: this.teamId } : { repos: this.repoId };
  }

  private filter(): StatsFilter {
    const to = new Date();
    const from = new Date();
    from.setDate(to.getDate() - (this.days - 1));
    const cloud = this.subscriptionId > 0;
    return {
      from: isoDay(from), to: isoDay(to),
      teamIds: this.teamId > 0 ? [this.teamId] : [],
      repoIds: !cloud && this.repoId > 0 ? [this.repoId] : [],
      branch: 'DEFAULT', sources: [], severities: [],
      exploitableOnly: false, assetType: cloud ? 'CLOUD' : 'CODE',
      subscriptionIds: cloud ? [this.subscriptionId] : [], criticalities: []
    };
  }

  private buildCharts(): void {
    if (!this.data || !this.shown) {
      return;
    }
    this.lineChartOptions = lineOptions(this.theme);
    this.barChartOptions = barOptions(this.theme);
    this.backlogChart = trendLines(this.data.backlog, this.theme);
    this.flowChart = flowColumns(this.data.introduced, this.data.fixed, this.data.suppressed, this.theme);
  }

  get periodLabel(): string {
    return this.data ? `${formatDate(this.data.overview.from)} – ${formatDate(this.data.overview.to)}` : '';
  }

  get previousLabel(): string {
    return `vs the ${PERIODS.find(p => p.days === this.days)?.label ?? 'period'} before`;
  }

  percent(value: number | null): string {
    return formatPercent(value);
  }

  get slaRows() {
    const status = this.theme.status;
    return SEVERITIES
      .map(severity => this.data?.sla.open.find(row => row.severity === severity))
      .filter((row): row is NonNullable<typeof row> => !!row && row.withinSla + row.atRisk + row.breached + row.noSla > 0)
      .map(row => ({
        severity: row.severity,
        label: row.severity.charAt(0) + row.severity.slice(1).toLowerCase(),
        breached: row.breached,
        atRisk: row.atRisk,
        within: row.withinSla,
        parts: [
          { label: 'Past SLA', value: row.breached, color: status.breached },
          { label: 'At risk', value: row.atRisk, color: status.atRisk },
          { label: 'Within SLA', value: row.withinSla, color: status.withinSla },
          { label: 'No SLA', value: row.noSla, color: status.noSla }
        ] as BarPart[]
      }));
  }

  get slaLegend(): BarPart[] {
    const status = this.theme.status;
    return [
      { label: 'Past SLA', value: 0, color: status.breached },
      { label: 'At risk', value: 0, color: status.atRisk },
      { label: 'Within SLA', value: 0, color: status.withinSla },
      { label: 'No SLA', value: 0, color: status.noSla }
    ];
  }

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
}
