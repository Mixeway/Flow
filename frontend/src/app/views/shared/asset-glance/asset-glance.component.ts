import { Component, EventEmitter, Input, OnChanges, OnDestroy, Output } from '@angular/core';
import { NgClass, NgIf } from '@angular/common';
import { Overview, StatsFilter } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { BarPart, SegmentedBarComponent } from '../../statistics/components/segmented-bar.component';
import { currentTheme, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { formatCount, formatDate, formatDays } from '../../statistics/stats-format';
import { isoDay } from '../../statistics/components/filter-bar.component';
import { RepositoryFocus } from '../../show-repo/repository-info/repository-info.component';

/**
 * The five numbers under a repository header, for a team or a cloud subscription:
 * open findings by severity, past SLA, exploitable, mean time to fix and the last scan.
 * Each of the first three opens those findings.
 */
@Component({
  selector: 'app-asset-glance',
  standalone: true,
  imports: [NgIf, NgClass, SegmentedBarComponent],
  template: `
    <div class="insights-ui repo-kpis" aria-label="Open findings at a glance">
      <button type="button" class="stat-tile drillable kpi-open" (click)="focus.emit('open')"
              [attr.aria-label]="'Open findings: ' + count(open) + ', show them'">
        <span class="stat-label">Open findings</span>
        <span class="stat-value">{{ count(open) }}</span>
        <app-segmented-bar [parts]="severityParts" name="Open findings by severity"></app-segmented-bar>
        <span class="kpi-severities">
          <span class="severity-tag severity-critical">{{ critical }} critical</span>
          <span class="severity-tag severity-high">{{ high }} high</span>
          <span class="severity-tag severity-medium">{{ medium }} medium</span>
          <span class="severity-tag severity-low">{{ low }} low</span>
        </span>
      </button>
      <button type="button" class="stat-tile drillable" (click)="focus.emit('breached')"
              [attr.aria-label]="'Past SLA: ' + count(breached) + ', show them'">
        <span class="stat-label">Past SLA</span>
        <span class="stat-value" [class.bad]="breached > 0">{{ count(breached) }}</span>
        <span class="stat-hint">Open past their fix-by date</span>
      </button>
      <button type="button" class="stat-tile drillable" (click)="focus.emit('exploitable')"
              [attr.aria-label]="'Exploitable: ' + count(exploitable) + ', show them'">
        <span class="stat-label">Exploitable</span>
        <span class="stat-value">{{ count(exploitable) }}</span>
        <span class="stat-hint">Known exploit or EPSS top 10%</span>
      </button>
      <div class="stat-tile">
        <span class="stat-label">Mean time to fix</span>
        <span class="stat-value">{{ days(mttrDays) }}<small *ngIf="mttrDays !== null"> d</small></span>
        <span class="stat-hint">Findings fixed in the last 3 years</span>
      </div>
      <div class="stat-tile">
        <span class="stat-label">Last scan</span>
        <span class="stat-value small-value" [class.bad]="stale" [title]="lastScanTitle">{{ lastScanLabel }}</span>
        <span class="stat-hint">Newest scan of these assets</span>
      </div>
    </div>
  `
})
export class AssetGlanceComponent implements OnChanges, OnDestroy {
  @Input() teamId = 0;
  @Input() repoId = 0;
  @Input() subscriptionId = 0;
  @Input() mttrDays: number | null = null;
  @Input() lastScan: string | null = null;
  /** Changes when findings changed, so the numbers load again. */
  @Input() refresh = 0;
  @Output() focus = new EventEmitter<RepositoryFocus>();

  overview: Overview | null = null;
  theme: StatsTheme = currentTheme();
  private readonly stopThemeWatch = onThemeChange(() => this.theme = currentTheme());

  constructor(private statsService: StatsV2Service) {}

  ngOnChanges(): void {
    if (this.teamId > 0 || this.repoId > 0 || this.subscriptionId > 0) {
      this.statsService.overview(this.filter()).subscribe({
        next: overview => this.overview = overview,
        error: () => this.overview = null
      });
    }
  }

  ngOnDestroy(): void {
    this.stopThemeWatch();
  }

  private filter(): StatsFilter {
    const to = new Date();
    const from = new Date();
    from.setDate(to.getDate() - 89);
    const cloud = this.subscriptionId > 0;
    return {
      from: isoDay(from), to: isoDay(to),
      teamIds: this.teamId > 0 ? [this.teamId] : [],
      repoIds: !cloud && this.repoId > 0 ? [this.repoId] : [],
      branch: 'DEFAULT', sources: [], severities: [], exploitableOnly: false,
      assetType: cloud ? 'CLOUD' : 'CODE',
      subscriptionIds: cloud ? [this.subscriptionId] : [], criticalities: []
    };
  }

  private severity(name: string): number {
    return Number(this.overview?.open.bySeverity?.[name] ?? 0);
  }

  get open(): number {
    return this.overview?.open.total ?? 0;
  }

  get critical(): number {
    return this.severity('CRITICAL');
  }

  get high(): number {
    return this.severity('HIGH');
  }

  get medium(): number {
    return this.severity('MEDIUM');
  }

  get low(): number {
    return this.severity('LOW') + this.severity('INFO');
  }

  get breached(): number {
    return this.overview?.open.slaBreached ?? 0;
  }

  get exploitable(): number {
    return this.overview?.open.exploitable ?? 0;
  }

  get severityParts(): BarPart[] {
    const color = this.theme.severity;
    return [
      { label: 'Critical', value: this.critical, color: color.CRITICAL },
      { label: 'High', value: this.high, color: color.HIGH },
      { label: 'Medium', value: this.medium, color: color.MEDIUM },
      { label: 'Low and info', value: this.low, color: color.LOW }
    ];
  }

  get daysSinceLastScan(): number | null {
    if (!this.lastScan) {
      return null;
    }
    const then = new Date(this.lastScan).getTime();
    if (Number.isNaN(then)) {
      return null;
    }
    return Math.floor((Date.now() - then) / 86_400_000);
  }

  get lastScanLabel(): string {
    const days = this.daysSinceLastScan;
    if (!this.lastScan || days == null) {
      return 'Never';
    }
    return days === 0 ? 'Today' : days === 1 ? 'Yesterday' : `${days} days ago`;
  }

  get lastScanTitle(): string {
    return this.lastScan ? `Last scan ${formatDate(this.lastScan)}` : 'Never scanned';
  }

  get stale(): boolean {
    const days = this.daysSinceLastScan;
    return !this.lastScan || days == null || days > 7;
  }

  count(value: number | null | undefined): string {
    return formatCount(value);
  }

  days(value: number | null): string {
    return formatDays(value);
  }
}
