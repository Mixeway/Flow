import { Component, DestroyRef, EventEmitter, Input, OnChanges, Output, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, forkJoin, Observable, of, Subject, switchMap } from 'rxjs';
import {
  BreakdownDimension,
  BreakdownRow,
  BreakdownSort,
  DrillDown,
  FindingsMetric,
  StatsFilter
} from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { StatsTheme } from '../stats-theme';
import { humanize } from '../stats-format';
import { RankingTableComponent } from '../components/ranking-table.component';
import { titleOf } from './overview-tab.component';

interface Ranking {
  dimension: BreakdownDimension;
  title: string;
  subtitle: string;
  nameLabel: string;
  limit: number;
  showTeam: boolean;
  narrowable: boolean;
}

const RANKINGS: Ranking[] = [
  { dimension: 'TEAM', title: 'Teams', subtitle: 'Click a team name to focus the page on it', nameLabel: 'Team', limit: 50, showTeam: false, narrowable: true },
  { dimension: 'REPOSITORY', title: 'Repositories', subtitle: 'Click a repository name to focus the page on it, ↗ to open it', nameLabel: 'Repository', limit: 50, showTeam: true, narrowable: true },
  { dimension: 'SOURCE', title: 'Sources', subtitle: 'Which scanners find what', nameLabel: 'Source', limit: 10, showTeam: false, narrowable: false },
  { dimension: 'VULNERABILITY', title: 'Most common vulnerabilities', subtitle: 'Across the repositories in scope', nameLabel: 'Vulnerability', limit: 15, showTeam: false, narrowable: false },
  { dimension: 'COMPONENT', title: 'Most vulnerable components', subtitle: 'Libraries and versions with open SCA findings', nameLabel: 'Component', limit: 15, showTeam: false, narrowable: false }
];

/** Rankings of teams, repositories, sources, vulnerabilities and components, each sorted on the server. */
@Component({
  selector: 'app-stats-teams-tab',
  standalone: true,
  imports: [NgIf, NgFor, RankingTableComponent],
  template: `
    <div class="stats-error" *ngIf="error">{{ error }}</div>
    <div class="stats-loading" *ngIf="loading && !rows">Loading statistics…</div>
    <div class="stats-tab" *ngIf="rows" [class.refreshing]="loading">
      <section class="stats-card" *ngFor="let ranking of rankings">
        <header class="stats-card-header">
          <div>
            <h3>{{ ranking.title }}</h3>
            <p class="stats-card-subtitle">{{ ranking.subtitle }}</p>
          </div>
        </header>
        <app-ranking-table [rows]="rows[ranking.dimension] ?? []" [dimension]="ranking.dimension" [sort]="sorts[ranking.dimension]"
                           [theme]="theme" [nameLabel]="ranking.nameLabel" [showTeam]="ranking.showTeam"
                           [narrowable]="ranking.narrowable"
                           (sortChange)="changeSort(ranking.dimension, $event)"
                           (drill)="open(ranking.dimension, $event.row, $event.metric)"
                           (narrow)="focus(ranking.dimension, $event)"></app-ranking-table>
      </section>
    </div>
  `
})
export class TeamsTabComponent implements OnChanges {
  @Input() filter!: StatsFilter;
  @Input() theme!: StatsTheme;
  @Output() drill = new EventEmitter<DrillDown>();
  @Output() narrow = new EventEmitter<Partial<StatsFilter>>();

  readonly rankings = RANKINGS;
  rows: Partial<Record<BreakdownDimension, BreakdownRow[]>> | null = null;
  sorts: Record<BreakdownDimension, BreakdownSort> = {
    TEAM: 'RISK', REPOSITORY: 'RISK', SOURCE: 'OPEN', SEVERITY: 'OPEN', VULNERABILITY: 'OPEN', COMPONENT: 'OPEN'
  };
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
        this.rows = result;
      }
    });
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['filter']) {
      this.reload();
    }
  }

  changeSort(dimension: BreakdownDimension, sort: BreakdownSort): void {
    this.sorts = { ...this.sorts, [dimension]: sort };
    this.reload();
  }

  private reload(): void {
    this.loading = true;
    this.load$.next();
  }

  private fetch(): Observable<Partial<Record<BreakdownDimension, BreakdownRow[]>> | null> {
    const requests: Partial<Record<BreakdownDimension, Observable<BreakdownRow[]>>> = {};
    for (const ranking of RANKINGS) {
      requests[ranking.dimension] = this.statsService.breakdown(this.filter, ranking.dimension, this.sorts[ranking.dimension], ranking.limit);
    }
    return forkJoin(requests).pipe(catchError(error => {
      this.error = error?.status === 404
        ? 'The chosen team or repository is not available to you.'
        : 'The statistics could not be loaded.';
      return of(null);
    }));
  }

  open(dimension: BreakdownDimension, row: BreakdownRow, metric: FindingsMetric): void {
    const title = `${dimension === 'SOURCE' ? humanize(row.label) : row.label}: ${titleOf(metric)}`;
    const filter = { ...this.filter };
    let vulnerabilityId: number | undefined;
    let componentId: number | undefined;
    switch (dimension) {
      case 'TEAM': filter.teamIds = [Number(row.key)]; break;
      case 'REPOSITORY': filter.repoIds = [Number(row.key)]; break;
      case 'SOURCE': filter.sources = [row.key]; break;
      case 'SEVERITY': filter.severities = [row.key]; break;
      case 'VULNERABILITY': vulnerabilityId = Number(row.key); break;
      case 'COMPONENT': componentId = Number(row.key); break;
    }
    this.drill.emit({ title, metric, filter, vulnerabilityId, componentId });
  }

  focus(dimension: BreakdownDimension, row: BreakdownRow): void {
    if (dimension === 'TEAM') {
      this.narrow.emit({ teamIds: [Number(row.key)], repoIds: [] });
    } else if (dimension === 'REPOSITORY') {
      this.narrow.emit({ repoIds: [Number(row.key)] });
    }
  }
}
