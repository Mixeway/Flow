import { Component, DestroyRef, Input, OnChanges, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, Observable, of, Subject, switchMap } from 'rxjs';
import type { ChartData, ChartOptions } from 'chart.js';
import { Coverage, StatsFilter } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { barMarks, barOptions, StatsTheme } from '../stats-theme';
import { formatBucket, formatCount, formatDate, formatPercent, humanize } from '../stats-format';
import { granularityOf } from '../stats-filters';
import { StatTileComponent } from '../components/stat-tile.component';
import { ChartCardComponent } from '../components/chart-card.component';

/** Whether the scanners run on the repositories in scope. Cloud subscriptions are scanned as a whole, so it is code only. */
@Component({
  selector: 'app-stats-coverage-tab',
  standalone: true,
  imports: [NgIf, NgFor, RouterLink, StatTileComponent, ChartCardComponent],
  template: `
    <div class="stats-empty" *ngIf="filter.assetType === 'CLOUD'">Scan coverage is counted for code repositories. Choose “Repositories” to see it.</div>
    <ng-container *ngIf="filter.assetType === 'CODE'">
      <div class="stats-error" *ngIf="error">{{ error }}</div>
      <div class="stats-loading" *ngIf="loading && !data">Loading statistics…</div>
      <div class="stats-tab" *ngIf="data as d" [class.refreshing]="loading">
        <p class="stats-period">Scans of {{ filter.branch === 'DEFAULT' ? 'default branches' : 'every branch' }} · source and severity filters do not apply here</p>
        <div class="stat-grid">
          <app-stat-tile label="Repositories" [value]="d.repositories"></app-stat-tile>
          <app-stat-tile label="Not scanned in 7 days" [value]="d.notScannedIn7Days" hint="Last scan older, or none"></app-stat-tile>
          <app-stat-tile label="Not scanned in 30 days" [value]="d.notScannedIn30Days" hint="Last scan older, or none"></app-stat-tile>
          <app-stat-tile label="Never scanned" [value]="d.neverScanned"></app-stat-tile>
        </div>

        <div class="card-grid two">
          <section class="stats-card">
            <header class="stats-card-header">
              <div>
                <h3>Repositories each scanner covered</h3>
                <p class="stats-card-subtitle">Scanned at least once in the period; DAST shows the status of its last run</p>
              </div>
            </header>
            <div class="meter-list">
              <div class="meter-row" *ngFor="let scanner of d.scanners">
                <span class="meter-name">{{ label(scanner.scanner) }}</span>
                <span class="meter" role="img" [attr.aria-label]="label(scanner.scanner) + ': ' + percent(scanner.coveragePct)">
                  <span class="meter-fill" [style.width.%]="scanner.coveragePct ?? 0" [style.background]="theme.single"></span>
                </span>
                <span class="meter-value">{{ percent(scanner.coveragePct) }} <span class="muted small">{{ scanner.repositoriesScanned }} of {{ d.repositories }}</span></span>
              </div>
            </div>
          </section>

          <app-chart-card title="Scans" type="bar" [data]="volumeChart" [options]="volumeOptions" [height]="240"
                          subtitle="Scans run in each day, week or month" emptyText="No scan ran in this period."></app-chart-card>
        </div>

        <section class="stats-card">
          <header class="stats-card-header">
            <div>
              <h3>Scanned longest ago</h3>
              <p class="stats-card-subtitle">Never scanned first</p>
            </div>
          </header>
          <div class="table-scroll">
            <table class="stats-table">
              <thead>
              <tr><th>Repository</th><th>Team</th><th>Last scan</th><th class="num">Days ago</th></tr>
              </thead>
              <tbody>
              <tr *ngFor="let row of d.stalest">
                <td><a [routerLink]="['/show-repo', row.repositoryId]">{{ row.repositoryName }}</a></td>
                <td class="muted">{{ row.teamName }}</td>
                <td>{{ row.lastScan ? date(row.lastScan) : 'Never' }}</td>
                <td class="num">{{ row.daysSinceLastScan ?? '–' }}</td>
              </tr>
              <tr *ngIf="!d.stalest.length"><td colspan="4" class="stats-empty">No repositories.</td></tr>
              </tbody>
            </table>
          </div>
        </section>
      </div>
    </ng-container>
  `
})
export class CoverageTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;

  data: Coverage | null = null;
  loading = false;
  error = '';
  volumeChart: ChartData<'bar'> | null = null;
  volumeOptions: ChartOptions<'bar'> = {};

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
        this.buildChart();
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['filter'] && this.filter.assetType === 'CODE') {
      this.loading = true;
      this.load$.next();
    } else if (changes['theme']) {
      this.buildChart();
    }
  }

  private fetch(): Observable<Coverage | null> {
    return this.statsService.coverage(this.filter, 20).pipe(catchError(error => {
      this.error = error?.status === 404
        ? 'The chosen team or repository is not available to you.'
        : 'The statistics could not be loaded.';
      return of(null);
    }));
  }

  private buildChart(): void {
    if (!this.data || !this.theme) {
      return;
    }
    const granularity = granularityOf(this.filter);
    this.volumeOptions = barOptions(this.theme);
    this.volumeOptions.plugins = { ...this.volumeOptions.plugins, legend: { display: false } };
    this.volumeChart = {
      labels: this.data.volume.map(point => formatBucket(point.bucket, granularity)),
      datasets: [{ label: 'Scans', data: this.data.volume.map(point => point.scans), ...barMarks(this.theme.single) }]
    };
  }

  label(value: string): string {
    return value === 'IAC' ? 'IaC' : value === 'SAST' || value === 'SCA' || value === 'DAST' ? value : humanize(value);
  }

  percent(value: number | null): string {
    return formatPercent(value);
  }

  date(value: string): string {
    return formatDate(value);
  }

  count(value: number): string {
    return formatCount(value);
  }
}
