import { Component, DestroyRef, EventEmitter, Input, OnChanges, Output, SimpleChanges } from '@angular/core';
import { NgClass, NgFor, NgIf, NgTemplateOutlet } from '@angular/common';
import { RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, forkJoin, Observable, of, Subject, switchMap } from 'rxjs';
import type { ChartData, ChartOptions } from 'chart.js';
import {
  Aging,
  DrillDown,
  FindingRow,
  FindingsMetric,
  Remediation,
  RemediationRow,
  Severity,
  Sla,
  SlaComplianceRow,
  SlaStatusRow,
  StatsFilter
} from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { barMarks, barOptions, StatsTheme } from '../stats-theme';
import { formatCount, formatDate, formatDays, formatPercent, humanize } from '../stats-format';
import { StatTileComponent } from '../components/stat-tile.component';
import { ChartCardComponent } from '../components/chart-card.component';
import { BarPart, SegmentedBarComponent } from '../components/segmented-bar.component';
import { SlaPolicyCardComponent } from '../components/sla-policy-card.component';

interface RemediationData {
  remediation: Remediation;
  sla: Sla;
  aging: Aging;
}

interface TeamCompliance {
  teamId: number;
  teamName: string;
  fixed: number;
  fixedWithinSla: number;
  bySeverity: Record<string, SlaComplianceRow>;
}

const AGE_BUCKETS = ['0–7 days', '8–30 days', '31–90 days', '91–180 days', 'Over 180 days'];
const FIX_BUCKETS = ['Up to 7 days', '8–30 days', '31–90 days', 'Over 90 days'];

/** How fast findings get fixed, how the open ones stand against their SLA, and how old the backlog is. */
@Component({
  selector: 'app-stats-remediation-tab',
  standalone: true,
  imports: [NgIf, NgFor, NgClass, NgTemplateOutlet, RouterLink, StatTileComponent, ChartCardComponent, SegmentedBarComponent,
    SlaPolicyCardComponent],
  templateUrl: './remediation-tab.component.html'
})
export class RemediationTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;
  @Output() drill = new EventEmitter<DrillDown>();

  data: RemediationData | null = null;
  loading = false;
  error = '';

  monthlyChart: ChartData<'bar'> | null = null;
  monthlyOptions: ChartOptions<'bar'> = {};
  agingChart: ChartData<'bar'> | null = null;
  agingOptions: ChartOptions<'bar'> = {};

  readonly severityColumns: Severity[] = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW'];
  private readonly load$ = new Subject<void>();

  constructor(private statsService: StatsV2Service, destroyRef: DestroyRef) {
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

  private fetch(): Observable<RemediationData | null> {
    return forkJoin({
      remediation: this.statsService.remediation(this.filter),
      sla: this.statsService.sla(this.filter, 10),
      aging: this.statsService.aging(this.filter, 10)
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
    const monthly = this.data.remediation.monthly;
    this.monthlyOptions = barOptions(this.theme);
    this.monthlyOptions.plugins = { ...this.monthlyOptions.plugins, legend: { display: false } };
    this.monthlyChart = {
      labels: monthly.map(point => new Date(`${point.month}T00:00:00`).toLocaleDateString('en-GB', { month: 'short', year: 'numeric' })),
      datasets: [{ label: 'Mean days to fix', data: monthly.map(point => point.mttrDays ?? 0), ...barMarks(this.theme.single) }]
    };

    const rows = this.data.aging.bySeverity;
    this.agingOptions = barOptions(this.theme, true, true);
    const values = (row: typeof rows[number]) => [row.days0to7, row.days8to30, row.days31to90, row.days91to180, row.over180];
    this.agingChart = {
      labels: rows.map(row => humanize(row.severity)),
      datasets: AGE_BUCKETS.map((bucket, index) => ({
        label: bucket,
        data: rows.map(row => values(row)[index]),
        ...barMarks(this.theme.age[index], 'horizontal')
      }))
    };
  }

  get overall(): RemediationRow | null {
    return this.data?.remediation.bySeverity.find(row => row.severity === 'ALL') ?? null;
  }

  get bySeverity(): RemediationRow[] {
    return this.data?.remediation.bySeverity.filter(row => row.severity !== 'ALL') ?? [];
  }

  get triageOverall() {
    return this.data?.remediation.triage.find(row => row.severity === 'ALL') ?? null;
  }

  get openSla(): SlaStatusRow[] {
    return this.data?.sla.open ?? [];
  }

  get teamCompliance(): TeamCompliance[] {
    const teams = new Map<number, TeamCompliance>();
    for (const row of this.data?.sla.compliance ?? []) {
      const team = teams.get(row.teamId) ?? { teamId: row.teamId, teamName: row.teamName, fixed: 0, fixedWithinSla: 0, bySeverity: {} };
      team.fixed += row.fixed;
      team.fixedWithinSla += row.fixedWithinSla;
      team.bySeverity[row.severity] = row;
      teams.set(row.teamId, team);
    }
    return [...teams.values()];
  }

  get fixLegend(): BarPart[] {
    return FIX_BUCKETS.map((label, index) => ({ label, value: 0, color: this.fixColor(index) }));
  }

  fixParts(row: RemediationRow): BarPart[] {
    return [row.within7, row.within30, row.within90, row.over90]
      .map((value, index) => ({ label: FIX_BUCKETS[index], value, color: this.fixColor(index) }));
  }

  slaParts(row: SlaStatusRow): BarPart[] {
    const status = this.theme.status;
    return [
      { label: 'Within SLA', value: row.withinSla, color: status.withinSla },
      { label: 'At risk', value: row.atRisk, color: status.atRisk },
      { label: 'Past SLA', value: row.breached, color: status.breached },
      { label: 'No SLA', value: row.noSla, color: status.noSla }
    ];
  }

  get slaLegend(): BarPart[] {
    return this.slaParts({ severity: 'CRITICAL', withinSla: 0, atRisk: 0, breached: 0, noSla: 0 });
  }

  /** The time-to-fix buckets reuse the age ramp: lighter is quicker. */
  private fixColor(index: number): string {
    return this.theme.age[[0, 1, 2, 4][index]];
  }

  open(title: string, metric: FindingsMetric, severity?: Severity, teamId?: number): void {
    const change: Partial<StatsFilter> = {};
    if (severity) {
      change.severities = [severity];
    }
    if (teamId !== undefined) {
      change.teamIds = [teamId];
    }
    this.drill.emit({ title, metric, filter: { ...this.filter, ...change } });
  }

  label(value: string): string {
    return humanize(value);
  }

  count(value: number): string {
    return formatCount(value);
  }

  days(value: number | null): string {
    return formatDays(value);
  }

  percent(value: number | null): string {
    return formatPercent(value);
  }

  date(value: string | null): string {
    return formatDate(value);
  }

  share(part: number, whole: number): number | null {
    return whole ? (part * 100) / whole : null;
  }

  trackFinding(_: number, row: FindingRow): number {
    return row.id;
  }
}
