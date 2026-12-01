import { Component, DestroyRef, EventEmitter, Input, OnChanges, Output, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, forkJoin, Observable, of, Subject, switchMap } from 'rxjs';
import {
  BreakdownDimension,
  BreakdownRow,
  BreakdownSort,
  Criticality,
  DrillDown,
  FindingsMetric,
  OWASP_CATEGORIES,
  StatsFilter
} from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { StatsTheme } from '../stats-theme';
import { humanize } from '../stats-format';
import { saveFile } from '../stats-download';
import { withAsset } from '../stats-filters';
import { RankingTableComponent } from '../components/ranking-table.component';
import { CriticalityService } from '../../../service/CriticalityService';
import { canSetCriticality, changeCriticality } from '../stats-criticality';
import { titleOf } from './overview-tab.component';

export interface Ranking {
  dimension: BreakdownDimension;
  title: string;
  subtitle: string;
  nameLabel: string;
  limit: number;
  showTeam: boolean;
  narrowable: boolean;
  sort: BreakdownSort;
}

/** Who has the findings: teams, repositories (or cloud subscriptions) and sources. */
export const RANKINGS_OF_TEAMS: Ranking[] = [
  { dimension: 'TEAM', title: 'Teams', subtitle: 'Click a team name to focus the page on it', nameLabel: 'Team', limit: 50, showTeam: false, narrowable: true, sort: 'RISK' },
  { dimension: 'REPOSITORY', title: 'Repositories', subtitle: 'Click a name to focus the page on it, ↗ to open it', nameLabel: 'Repository', limit: 50, showTeam: true, narrowable: true, sort: 'RISK' },
  { dimension: 'SOURCE', title: 'Sources', subtitle: 'Which scanners find what', nameLabel: 'Source', limit: 10, showTeam: false, narrowable: false, sort: 'OPEN' }
];

/** What the findings are: OWASP Top 10 categories, CWE weaknesses, vulnerabilities and components. */
export const RANKINGS_OF_FINDINGS: Ranking[] = [
  { dimension: 'OWASP', title: 'OWASP Top 10', subtitle: 'Categories of 2021, from the CWEs the scanners report; every SCA finding counts as A06', nameLabel: 'Category', limit: 11, showTeam: false, narrowable: false, sort: 'OPEN' },
  { dimension: 'CWE', title: 'Most common weaknesses (CWE)', subtitle: 'A finding with several CWEs counts in each of them', nameLabel: 'Weakness', limit: 15, showTeam: false, narrowable: false, sort: 'OPEN' },
  { dimension: 'VULNERABILITY', title: 'Most common vulnerabilities', subtitle: 'Across everything in scope', nameLabel: 'Vulnerability', limit: 15, showTeam: false, narrowable: false, sort: 'OPEN' },
  { dimension: 'COMPONENT', title: 'Most vulnerable components', subtitle: 'Libraries and versions with open SCA findings', nameLabel: 'Component', limit: 15, showTeam: false, narrowable: false, sort: 'OPEN' }
];

/** Rankings from /breakdown, each sorted on the server and exportable as CSV. */
@Component({
  selector: 'app-stats-rankings-tab',
  standalone: true,
  imports: [NgIf, NgFor, RankingTableComponent],
  template: `
    <div class="stats-error" *ngIf="error">{{ error }}</div>
    <div class="stats-loading" *ngIf="loading && !rows">Loading statistics…</div>
    <div class="stats-tab" *ngIf="rows" [class.refreshing]="loading">
      <section class="stats-card" *ngFor="let ranking of rankings">
        <header class="stats-card-header">
          <div>
            <h3>{{ title(ranking) }}</h3>
            <p class="stats-card-subtitle">{{ ranking.subtitle }}</p>
          </div>
          <button type="button" class="view-toggle" [disabled]="!(rows[ranking.dimension]?.length) || exporting === ranking.dimension"
                  (click)="export(ranking)">{{ exporting === ranking.dimension ? 'Exporting…' : 'Export CSV' }}</button>
        </header>
        <app-ranking-table [rows]="rows[ranking.dimension] ?? []" [dimension]="ranking.dimension" [sort]="sortOf(ranking)"
                           [theme]="theme" [nameLabel]="nameLabel(ranking)" [showTeam]="ranking.showTeam"
                           [narrowable]="ranking.narrowable" [cloud]="filter.assetType === 'CLOUD'"
                           [canSetCriticality]="mayChangeCriticality"
                           (criticalityChange)="setCriticality($event.row, $event.criticality)"
                           (sortChange)="changeSort(ranking.dimension, $event)"
                           (drill)="open(ranking.dimension, $event.row, $event.metric)"
                           (narrow)="focus(ranking.dimension, $event)"></app-ranking-table>
      </section>
    </div>
  `
})
export class RankingsTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;
  @Input() rankings: Ranking[] = [];
  @Output() drill = new EventEmitter<DrillDown>();
  @Output() narrow = new EventEmitter<Partial<StatsFilter>>();

  rows: Partial<Record<BreakdownDimension, BreakdownRow[]>> | null = null;
  sorts: Partial<Record<BreakdownDimension, BreakdownSort>> = {};
  loading = false;
  error = '';
  exporting: BreakdownDimension | null = null;
  readonly mayChangeCriticality = canSetCriticality();

  private readonly load$ = new Subject<void>();

  constructor(private statsService: StatsV2Service, private criticalityService: CriticalityService, destroyRef: DestroyRef) {
    this.load$.pipe(
      switchMap(() => this.fetch()),
      takeUntilDestroyed(destroyRef)
    ).subscribe(result => {
      this.loading = false;
      if (result) {
        this.error = '';
        this.rows = result;
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['rankings']) {
      this.sorts = Object.fromEntries(this.rankings.map(ranking => [ranking.dimension, ranking.sort]));
    }
    if (changes['filter'] || changes['rankings']) {
      this.reload();
    }
  }

  changeSort(dimension: BreakdownDimension, sort: BreakdownSort): void {
    this.sorts = { ...this.sorts, [dimension]: sort };
    this.reload();
  }

  title(ranking: Ranking): string {
    return ranking.dimension === 'REPOSITORY' && this.filter.assetType === 'CLOUD' ? 'Cloud subscriptions' : ranking.title;
  }

  nameLabel(ranking: Ranking): string {
    return ranking.dimension === 'REPOSITORY' && this.filter.assetType === 'CLOUD' ? 'Subscription' : ranking.nameLabel;
  }

  private reload(): void {
    this.loading = true;
    this.load$.next();
  }

  private fetch(): Observable<Partial<Record<BreakdownDimension, BreakdownRow[]>> | null> {
    const requests: Partial<Record<BreakdownDimension, Observable<BreakdownRow[]>>> = {};
    for (const ranking of this.rankings) {
      requests[ranking.dimension] = this.statsService.breakdown(this.filter, ranking.dimension, this.sortOf(ranking), ranking.limit);
    }
    return forkJoin(requests).pipe(catchError(error => {
      this.error = error?.status === 404
        ? 'The chosen team, repository or subscription is not available to you.'
        : 'The statistics could not be loaded.';
      return of(null);
    }));
  }

  setCriticality(row: BreakdownRow, criticality: Criticality): void {
    changeCriticality(this.criticalityService, this.filter, Number(row.key), criticality).subscribe({
      next: () => this.reload(),
      error: error => this.error = error?.status === 403 || error?.status === 404
        ? `You may not change the criticality of ${row.label}.` : 'The criticality could not be changed.'
    });
  }

  export(ranking: Ranking): void {
    this.exporting = ranking.dimension;
    this.statsService.breakdownCsv(this.filter, ranking.dimension, this.sortOf(ranking)).subscribe({
      next: blob => {
        saveFile(blob, `${ranking.dimension.toLowerCase()}-ranking.csv`);
        this.exporting = null;
      },
      error: () => {
        this.error = 'The ranking could not be exported.';
        this.exporting = null;
      }
    });
  }

  open(dimension: BreakdownDimension, row: BreakdownRow, metric: FindingsMetric): void {
    const drill: DrillDown = { title: `${this.rowName(dimension, row)}: ${titleOf(metric)}`, metric, filter: { ...this.filter } };
    switch (dimension) {
      case 'TEAM': drill.filter.teamIds = [Number(row.key)]; break;
      case 'REPOSITORY': drill.filter = withAsset(this.filter, Number(row.key)); break;
      case 'SOURCE': drill.filter.sources = [row.key]; break;
      case 'SEVERITY': drill.filter.severities = [row.key]; break;
      case 'VULNERABILITY': drill.vulnerabilityId = Number(row.key); break;
      case 'COMPONENT': drill.componentId = Number(row.key); break;
      case 'CWE': drill.cweId = Number(row.key); break;
      case 'OWASP': drill.owaspCategory = row.key; break;
    }
    this.drill.emit(drill);
  }

  focus(dimension: BreakdownDimension, row: BreakdownRow): void {
    if (dimension === 'TEAM') {
      this.narrow.emit({ teamIds: [Number(row.key)], repoIds: [], subscriptionIds: [] });
    } else if (dimension === 'REPOSITORY') {
      const focused = withAsset(this.filter, Number(row.key));
      this.narrow.emit({ repoIds: focused.repoIds, subscriptionIds: focused.subscriptionIds });
    }
  }

  private rowName(dimension: BreakdownDimension, row: BreakdownRow): string {
    if (dimension === 'SOURCE' || dimension === 'SEVERITY') {
      return humanize(row.label);
    }
    if (dimension === 'OWASP') {
      return `${row.key === 'NONE' ? '' : row.key + ' '}${OWASP_CATEGORIES[row.key] ?? row.key}`;
    }
    return row.label;
  }

  sortOf(ranking: Ranking): BreakdownSort {
    return this.sorts[ranking.dimension] ?? ranking.sort;
  }
}
