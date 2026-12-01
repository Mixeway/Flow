import { Component, DestroyRef, EventEmitter, Input, OnChanges, OnInit, Output, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, of, Subject, switchMap } from 'rxjs';
import {
  BreakdownDimension,
  BreakdownRow,
  BreakdownSort,
  DrillDown,
  FindingsMetric,
  StatsFilter
} from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { currentTheme, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { formatCount } from '../../statistics/stats-format';
import { isoDay } from '../../statistics/components/filter-bar.component';
import { RankingTableComponent } from '../../statistics/components/ranking-table.component';
import { FindingsDrilldownComponent } from '../../statistics/components/findings-drilldown.component';

/** Something the inventory lists even when it has no findings: a team, a subscription, a component. */
export interface InventoryEntry {
  key: string;
  label: string;
  teamName?: string | null;
}

const PERIOD_DAYS = 90;
const PAGE = 50;
const LIMIT = 500;

const METRIC_TITLES: Record<string, string> = {
  OPEN: 'open findings', EXPLOITABLE: 'exploitable findings', BREACHED: 'findings past their SLA',
  INTRODUCED: 'new findings', FIXED: 'fixed findings'
};

/**
 * A ranking by risk from the statistics (teams, cloud subscriptions, vulnerabilities, components), with the things
 * that have no findings listed after them, so it doubles as the inventory. Search and the team filter narrow it,
 * the column headers sort it on the server, and every count opens the findings behind it.
 */
@Component({
  selector: 'app-risk-inventory',
  standalone: true,
  imports: [NgIf, NgFor, FormsModule, RankingTableComponent, FindingsDrilldownComponent],
  host: { style: 'display: block' },
  template: `
    <div class="insights-ui risk-inventory">
      <div class="repo-list-filters" role="group" [attr.aria-label]="'Filter ' + nameLabel.toLowerCase() + 's'">
        <input type="search" class="filter-input repo-search" [placeholder]="searchPlaceholder"
               [attr.aria-label]="searchPlaceholder" [(ngModel)]="search" (ngModelChange)="shown = page">
        <select class="filter-input" *ngIf="teamFilter && teams.length > 1" aria-label="Team" [ngModel]="teamId"
                (ngModelChange)="setTeam($event)">
          <option [ngValue]="null">All teams</option>
          <option *ngFor="let team of teams" [ngValue]="team.id">{{ team.name }}</option>
        </select>
        <select class="filter-input small" *ngIf="sourceFilter && sourceOptions.length > 1" aria-label="Scanner"
                [ngModel]="source" (ngModelChange)="setSource($event)">
          <option [ngValue]="null">All scanners</option>
          <option *ngFor="let option of sourceOptions" [ngValue]="option">{{ sourceLabel(option) }}</option>
        </select>
        <div class="chip-group" role="group" aria-label="Show" *ngIf="inventory">
          <button type="button" class="chip" [class.active]="onlyWithFindings" [attr.aria-pressed]="onlyWithFindings"
                  (click)="onlyWithFindings = true; shown = page">With open findings <span class="chip-count">{{ withFindings }}</span></button>
          <button type="button" class="chip" [class.active]="!onlyWithFindings" [attr.aria-pressed]="!onlyWithFindings"
                  (click)="onlyWithFindings = false; shown = page">All <span class="chip-count">{{ all.length }}</span></button>
        </div>
        <span class="muted small inventory-note">New, fixed and MTTR: last {{ periodDays }} days</span>
      </div>

      <div class="stats-error" *ngIf="error">{{ error }}</div>
      <div class="stats-loading" *ngIf="loading && !rows">Loading…</div>

      <div [class.refreshing]="loading && rows" *ngIf="rows">
        <app-ranking-table [rows]="visible" [dimension]="dimension" [sort]="sort" [theme]="theme" [nameLabel]="nameLabel"
                           [showTeam]="showTeam" [narrowable]="true" [cloud]="cloud"
                           [emptyText]="emptyMessage"
                           (sortChange)="setSort($event)"
                           (drill)="openFindings($event.row, $event.metric)"
                           (narrow)="choose($event)"></app-ranking-table>
        <div class="findings-footer">
          <span class="muted small">{{ count(filtered.length) }} {{ filtered.length === 1 ? nameLabel.toLowerCase() : plural }}
            <ng-container *ngIf="truncated"> · the {{ limit }} riskiest are ranked</ng-container></span>
          <button type="button" class="view-toggle" *ngIf="filtered.length > shown" (click)="shown = shown + page">Show more</button>
        </div>
      </div>
    </div>
    <app-findings-drilldown [drill]="drill" (closed)="drill = null"></app-findings-drilldown>
  `
})
export class RiskInventoryComponent implements OnInit, OnChanges {
  @Input() dimension: BreakdownDimension = 'TEAM';
  /** Cloud subscriptions instead of repositories. */
  @Input() cloud = false;
  /** Only findings of these sources, e.g. SCA for components. */
  @Input() sources: string[] = [];
  @Input() nameLabel = 'Name';
  @Input() plural = 'items';
  @Input() showTeam = false;
  @Input() teamFilter = true;
  /** Offer a choice of scanner. */
  @Input() sourceFilter = false;
  @Input() searchPlaceholder = 'Search';
  /** Everything there is, with or without findings; null lists only what has findings. */
  @Input() entries: InventoryEntry[] | null = null;
  /** Changes when the data changed elsewhere, so the ranking loads again. */
  @Input() refresh = 0;
  /** A name was clicked; when nobody listens, the open findings behind it are shown. */
  @Output() picked = new EventEmitter<BreakdownRow>();
  /** Lists every team or cloud subscription the user may see, with or without findings, instead of {@link entries}. */
  @Input() scopeInventory: 'TEAMS' | 'SUBSCRIPTIONS' | null = null;

  readonly page = PAGE;
  readonly periodDays = PERIOD_DAYS;
  readonly limit = LIMIT;
  rows: BreakdownRow[] | null = null;
  sort: BreakdownSort = 'RISK';
  search = '';
  teamId: number | null = null;
  source: string | null = null;
  sourceOptions: string[] = [];
  teams: { id: number; name: string }[] = [];
  onlyWithFindings = true;
  shown = PAGE;
  loading = false;
  error = '';
  drill: DrillDown | null = null;
  theme: StatsTheme = currentTheme();

  private scopeEntries: InventoryEntry[] | null = null;
  private readonly load$ = new Subject<void>();

  constructor(private statsService: StatsV2Service, private destroyRef: DestroyRef) {}

  ngOnInit(): void {
    this.load$.pipe(
      switchMap(() => {
        this.loading = true;
        return this.statsService.breakdown(this.filter(), this.dimension, this.sort, LIMIT).pipe(catchError(error => {
          this.error = error?.status === 404 ? 'The chosen team is not available to you.' : 'The ranking could not be loaded.';
          return of(null);
        }));
      }),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(rows => {
      this.loading = false;
      if (rows) {
        this.error = '';
        this.rows = rows;
      }
    });
    this.loadScope();
    const stop = onThemeChange(() => this.theme = currentTheme());
    this.destroyRef.onDestroy(stop);
    this.load$.next();
  }

  /** The teams to filter by and, for a scope inventory, everything the user may see. */
  private loadScope(): void {
    if (this.teamFilter || this.sourceFilter || this.scopeInventory) {
      this.statsService.filters().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
        next: options => {
          this.teams = options.teams;
          this.sourceOptions = options.sources.filter(source => !source.startsWith('CLOUD'));
          const teamName = new Map(options.teams.map(team => [team.id, team.name]));
          if (this.scopeInventory === 'TEAMS') {
            this.scopeEntries = options.teams.map(team => ({ key: String(team.id), label: team.name }));
          } else if (this.scopeInventory === 'SUBSCRIPTIONS') {
            this.scopeEntries = options.cloudSubscriptions.map(subscription => ({
              key: String(subscription.id), label: subscription.name, teamName: teamName.get(subscription.teamId) ?? null
            }));
          }
        },
        error: () => this.teams = []
      });
    }
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['refresh'] && !changes['refresh'].firstChange) {
      this.loadScope();
      this.load$.next();
    }
  }

  setSort(sort: BreakdownSort): void {
    this.sort = sort;
    this.load$.next();
  }

  setSource(source: string | null): void {
    this.source = source;
    this.shown = PAGE;
    this.load$.next();
  }

  sourceLabel(source: string): string {
    return ({ SAST: 'SAST', SCA: 'SCA (dependencies)', IAC: 'IaC', SECRETS: 'Secrets', DAST: 'DAST', GITLAB_SCANNER: 'GitLab' } as Record<string, string>)[source] ?? source;
  }

  setTeam(teamId: number | null): void {
    this.teamId = teamId;
    this.shown = PAGE;
    this.load$.next();
  }

  private filter(): StatsFilter {
    const to = new Date();
    const from = new Date();
    from.setDate(to.getDate() - (PERIOD_DAYS - 1));
    return {
      from: isoDay(from), to: isoDay(to), teamIds: this.teamId != null ? [this.teamId] : [], repoIds: [],
      branch: 'DEFAULT', sources: this.source ? [this.source] : this.sources, severities: [], exploitableOnly: false,
      assetType: this.cloud ? 'CLOUD' : 'CODE', subscriptionIds: [], criticalities: []
    };
  }

  /** The ranked rows, then everything else the inventory holds, as rows without findings. */
  get all(): BreakdownRow[] {
    const ranked = this.rows ?? [];
    const entries = this.inventory;
    if (!entries) {
      return ranked;
    }
    const known = new Set(ranked.map(row => row.key));
    const team = this.teams.find(candidate => candidate.id === this.teamId)?.name;
    const rest = entries
      .filter(entry => !known.has(entry.key) && (!team || entry.teamName === team || this.dimension === 'TEAM' && entry.label === team))
      .map(entry => empty(entry));
    return [...ranked, ...rest];
  }

  get inventory(): InventoryEntry[] | null {
    return this.entries ?? this.scopeEntries;
  }

  get withFindings(): number {
    return (this.rows ?? []).filter(row => row.open > 0).length;
  }

  get filtered(): BreakdownRow[] {
    const search = this.search.trim().toLowerCase();
    return this.all.filter(row => (!this.inventory || !this.onlyWithFindings || row.open > 0)
      && (!search || `${row.label ?? ''} ${row.teamName ?? ''}`.toLowerCase().includes(search)));
  }

  get visible(): BreakdownRow[] {
    return this.filtered.slice(0, this.shown);
  }

  get truncated(): boolean {
    return (this.rows?.length ?? 0) >= LIMIT;
  }

  get emptyMessage(): string {
    return this.search ? 'Nothing matches this search.'
      : this.inventory && this.onlyWithFindings ? 'Nothing has open findings. Choose All to see everything.' : 'Nothing to show yet.';
  }

  choose(row: BreakdownRow): void {
    if (this.picked.observed) {
      this.picked.emit(row);
    } else {
      this.openFindings(row, 'OPEN');
    }
  }

  openFindings(row: BreakdownRow, metric: FindingsMetric): void {
    const drill: DrillDown = { title: `${row.label}: ${METRIC_TITLES[metric] ?? 'findings'}`, metric, filter: this.filter() };
    switch (this.dimension) {
      case 'TEAM': drill.filter.teamIds = [Number(row.key)]; break;
      case 'REPOSITORY':
        if (this.cloud) {
          drill.filter.subscriptionIds = [Number(row.key)];
        } else {
          drill.filter.repoIds = [Number(row.key)];
        }
        break;
      case 'VULNERABILITY': drill.vulnerabilityId = Number(row.key); break;
      case 'COMPONENT': drill.componentId = Number(row.key); break;
      default: break;
    }
    this.drill = drill;
  }

  count(value: number): string {
    return formatCount(value);
  }
}

function empty(entry: InventoryEntry): BreakdownRow {
  return {
    key: entry.key, label: entry.label, teamName: entry.teamName ?? null, owaspCategory: null, criticality: null,
    open: 0, critical: 0, high: 0, medium: 0, low: 0, exploitable: 0, breached: 0, riskScore: 0,
    affectedRepositories: 0, introduced: 0, fixed: 0, mttrDays: null
  };
}
