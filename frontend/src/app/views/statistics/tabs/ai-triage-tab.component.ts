import { Component, DestroyRef, EventEmitter, Input, OnChanges, Output, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, Observable, of, Subject, switchMap } from 'rxjs';
import { AiTriage, DrillDown, StatsFilter } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { StatsTheme } from '../stats-theme';
import { formatCount, formatPercent, humanize } from '../stats-format';
import { StatTileComponent } from '../components/stat-tile.component';
import { BarPart, SegmentedBarComponent } from '../components/segmented-bar.component';

/** What the AI verification made of the findings first found in the period. */
@Component({
  selector: 'app-stats-ai-triage-tab',
  standalone: true,
  imports: [NgIf, NgFor, StatTileComponent, SegmentedBarComponent],
  template: `
    <div class="stats-error" *ngIf="error">{{ error }}</div>
    <div class="stats-loading" *ngIf="loading && !data">Loading statistics…</div>
    <div class="stats-tab" *ngIf="data as d" [class.refreshing]="loading">
      <p class="stats-period">Findings first found in the period, and what the AI verification said about them</p>
      <div class="stat-grid">
        <app-stat-tile label="New findings" [value]="d.introduced" [drillable]="d.introduced > 0"
                       (open)="openNew()"></app-stat-tile>
        <app-stat-tile label="Verified by AI" [value]="d.verified" [hint]="percent(d.verifiedPct) + ' of the new findings'"></app-stat-tile>
        <app-stat-tile label="Confirmed" [value]="d.truePositive" hint="Judged true positive"></app-stat-tile>
        <app-stat-tile label="False positives" [value]="d.falsePositive" [hint]="d.autoSuppressed + ' suppressed as such'"></app-stat-tile>
        <app-stat-tile label="Uncertain" [value]="d.uncertain" hint="Left for a person to judge"></app-stat-tile>
      </div>

      <div class="card-grid two">
        <section class="stats-card">
          <header class="stats-card-header">
            <div>
              <h3>Verdicts</h3>
              <p class="stats-card-subtitle">Of the {{ count(d.verified) }} verified new findings</p>
            </div>
          </header>
          <div class="stats-card-body">
            <app-segmented-bar [parts]="verdictParts" [tall]="true" [legend]="true" name="AI verdicts"></app-segmented-bar>
          </div>
        </section>
        <section class="stats-card">
          <header class="stats-card-header">
            <div>
              <h3>How sure the AI was</h3>
              <p class="stats-card-subtitle">Confidence of the verdicts: below 0.5, 0.5 to 0.8, 0.8 and above</p>
            </div>
          </header>
          <div class="stats-card-body">
            <app-segmented-bar [parts]="confidenceParts" [tall]="true" [legend]="true" name="Confidence of the AI verdicts"></app-segmented-bar>
          </div>
        </section>
      </div>

      <section class="stats-card">
        <header class="stats-card-header">
          <div>
            <h3>By source</h3>
            <p class="stats-card-subtitle">Which scanners' findings the AI verifies</p>
          </div>
        </header>
        <app-segmented-bar class="legend-only" [parts]="verdictLegend" [legend]="true" [legendOnly]="true" name="Verdicts"></app-segmented-bar>
        <div class="table-scroll">
          <table class="stats-table">
            <thead>
            <tr>
              <th>Source</th>
              <th class="num">New</th>
              <th class="num">Verified</th>
              <th class="bar-col">Verdicts</th>
              <th class="num">Confirmed</th>
              <th class="num">False positive</th>
              <th class="num">Uncertain</th>
            </tr>
            </thead>
            <tbody>
            <tr *ngFor="let row of d.bySource">
              <td class="strong">{{ label(row.source) }}</td>
              <td class="num">{{ count(row.introduced) }}</td>
              <td class="num">{{ count(row.verified) }} <span class="muted small">{{ percent(share(row.verified, row.introduced)) }}</span></td>
              <td class="bar-col"><app-segmented-bar [parts]="sourceParts(row)" [name]="'AI verdicts on ' + label(row.source)"></app-segmented-bar></td>
              <td class="num">{{ count(row.truePositive) }}</td>
              <td class="num">{{ count(row.falsePositive) }}</td>
              <td class="num">{{ count(row.uncertain) }}</td>
            </tr>
            <tr *ngIf="!d.bySource.length"><td colspan="7" class="stats-empty">No new findings in this period.</td></tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>
  `
})
export class AiTriageTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;
  @Output() drill = new EventEmitter<DrillDown>();

  data: AiTriage | null = null;
  loading = false;
  error = '';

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
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['filter']) {
      this.loading = true;
      this.load$.next();
    }
  }

  private fetch(): Observable<AiTriage | null> {
    return this.statsService.aiTriage(this.filter).pipe(catchError(error => {
      this.error = error?.status === 404
        ? 'The chosen team, repository or subscription is not available to you.'
        : 'The statistics could not be loaded.';
      return of(null);
    }));
  }

  /** The verdicts are three identities, so they take the first three categorical slots. */
  get verdictParts(): BarPart[] {
    const d = this.data!;
    return this.verdicts(d.truePositive, d.falsePositive, d.uncertain);
  }

  get verdictLegend(): BarPart[] {
    return this.verdicts(0, 0, 0);
  }

  sourceParts(row: { truePositive: number; falsePositive: number; uncertain: number }): BarPart[] {
    return this.verdicts(row.truePositive, row.falsePositive, row.uncertain);
  }

  /** Confidence is ordered, so it takes the blue ramp: darker is surer. */
  get confidenceParts(): BarPart[] {
    const age = this.theme.age;
    const bands: Record<string, { label: string; color: string }> = {
      LOW: { label: 'Below 0.5', color: age[0] },
      MEDIUM: { label: '0.5 to 0.8', color: age[2] },
      HIGH: { label: '0.8 and above', color: age[4] }
    };
    return (this.data?.confidence ?? []).map(band => ({ label: bands[band.band].label, value: band.verdicts, color: bands[band.band].color }));
  }

  private verdicts(truePositive: number, falsePositive: number, uncertain: number): BarPart[] {
    const slots = this.theme.categorical;
    return [
      { label: 'Confirmed', value: truePositive, color: slots[0] },
      { label: 'False positive', value: falsePositive, color: slots[1] },
      { label: 'Uncertain', value: uncertain, color: slots[2] }
    ];
  }

  openNew(): void {
    this.drill.emit({ title: 'Findings first found in the period', metric: 'INTRODUCED', filter: this.filter });
  }

  share(part: number, whole: number): number | null {
    return whole ? (part * 100) / whole : null;
  }

  label(value: string): string {
    return value === 'IAC' ? 'IaC' : value === 'SAST' || value === 'SCA' || value === 'DAST' ? value : humanize(value);
  }

  percent(value: number | null): string {
    return formatPercent(value);
  }

  count(value: number): string {
    return formatCount(value);
  }
}
