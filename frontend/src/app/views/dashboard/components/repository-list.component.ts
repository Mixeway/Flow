import { Component, DestroyRef, EventEmitter, Input, OnChanges, OnInit, Output } from '@angular/core';
import { NgClass, NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, debounceTime, forkJoin, of, Subject, switchMap } from 'rxjs';
import { CRITICALITIES, Criticality } from '../../../model/stats-v2.models';
import {
  RepositoryAttention,
  RepositoryPage,
  RepositoryQuery,
  RepositoryRow,
  RepositorySort,
  ScanStatus
} from '../../../model/repository-list.models';
import { RepositoryListService } from '../../../service/RepositoryListService';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { RepoService } from '../../../service/RepoService';
import { CriticalityService } from '../../../service/CriticalityService';
import { currentTheme, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { formatCount, formatDate } from '../../statistics/stats-format';
import { BarPart, SegmentedBarComponent } from '../../statistics/components/segmented-bar.component';

interface Scanner {
  key: keyof RepositoryRow['scanners'];
  label: string;
}

const SCANNERS: Scanner[] = [
  { key: 'sast', label: 'SAST' }, { key: 'sca', label: 'SCA' }, { key: 'iac', label: 'IaC' },
  { key: 'secrets', label: 'Secrets' }, { key: 'gitlab', label: 'GitLab' }, { key: 'dast', label: 'DAST' }
];

const ATTENTION: { key: RepositoryAttention; label: string; title: string }[] = [
  { key: 'CRITICAL', label: 'Critical open', title: 'Repositories with an open critical finding' },
  { key: 'BREACHED', label: 'Past SLA', title: 'Repositories with an open finding past its SLA' },
  { key: 'EXPLOITABLE', label: 'Exploitable', title: 'Repositories with an open finding of a vulnerability with a known exploit or a high EPSS' },
  { key: 'STALE', label: 'Not scanned in 7 days', title: 'Repositories never scanned, or not in the last 7 days' }
];

const DEFAULT_QUERY: RepositoryQuery = {
  teamIds: [], criticalities: [], search: '', attention: [], sort: 'RISK', ascending: false, page: 0, size: 25
};

/**
 * The repositories of the dashboard, the riskiest first. Each row says at a glance how bad it is (risk, open
 * findings by severity, past the SLA), where it is heading (the backlog of the last two weeks) and whether it is
 * still watched (the scanners and the last scan). Filters live in the address, so a view can be shared.
 */
@Component({
  selector: 'app-repository-list',
  standalone: true,
  imports: [NgIf, NgFor, NgClass, FormsModule, RouterLink, SegmentedBarComponent],
  templateUrl: './repository-list.component.html'
})
export class RepositoryListComponent implements OnInit, OnChanges {
  /** Whether the user may run scans and change teams, tokens or criticality. */
  @Input() canManage = false;
  /** Changes when repositories were added or changed elsewhere, so the list loads again. */
  @Input() refresh = 0;
  @Output() changeTeam = new EventEmitter<RepositoryRow[]>();
  @Output() changeToken = new EventEmitter<RepositoryRow[]>();
  /** A message for the page to show, such as the outcome of a bulk action. */
  @Output() notice = new EventEmitter<{ color: 'success' | 'danger'; text: string }>();

  readonly scanners = SCANNERS;
  readonly attentionFilters = ATTENTION;
  readonly criticalities = CRITICALITIES;

  query: RepositoryQuery = { ...DEFAULT_QUERY };
  data: RepositoryPage | null = null;
  teams: { id: number; name: string }[] = [];
  loading = false;
  error = '';
  selected = new Map<number, RepositoryRow>();
  theme: StatsTheme = currentTheme();
  busy = false;

  private readonly load$ = new Subject<RepositoryQuery>();
  private readonly search$ = new Subject<string>();

  constructor(private repositoryListService: RepositoryListService, private statsService: StatsV2Service,
              private repoService: RepoService, private criticalityService: CriticalityService,
              private route: ActivatedRoute, private router: Router, private destroyRef: DestroyRef) {}

  ngOnInit(): void {
    this.load$.pipe(
      switchMap(query => this.repositoryListService.list(query).pipe(catchError(error => {
        this.error = error?.status === 404 ? 'The chosen team is not available to you.' : 'The repositories could not be loaded.';
        return of(null);
      }))),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(page => {
      this.loading = false;
      if (page) {
        this.error = '';
        this.data = page;
      }
    });
    this.search$.pipe(debounceTime(300), takeUntilDestroyed(this.destroyRef))
      .subscribe(search => this.update({ search, page: 0 }));
    this.statsService.filters().pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({ next: options => this.teams = options.teams, error: () => this.teams = [] });
    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(params => {
      this.query = readQuery(params);
      this.reload();
    });
    const stop = onThemeChange(() => this.theme = currentTheme());
    this.destroyRef.onDestroy(stop);
  }

  ngOnChanges(): void {
    if (this.data) {
      this.reload();
    }
  }

  reload(): void {
    this.loading = true;
    this.load$.next(this.query);
  }

  /** Changes the query; it lives in the address, which reloads the list. */
  update(change: Partial<RepositoryQuery>): void {
    const query = { ...this.query, ...change };
    this.selected.clear();
    this.router.navigate([], {
      relativeTo: this.route,
      queryParamsHandling: 'merge',
      replaceUrl: true,
      queryParams: {
        q: query.search || null,
        team: query.teamIds.length ? query.teamIds.join(',') : null,
        crit: query.criticalities.length ? query.criticalities.join(',') : null,
        attn: query.attention.length ? query.attention.join(',') : null,
        sort: query.sort === 'RISK' ? null : query.sort,
        asc: query.ascending ? 'true' : null,
        page: query.page ? String(query.page) : null
      }
    });
  }

  searchChanged(search: string): void {
    this.query = { ...this.query, search };
    this.search$.next(search);
  }

  toggleAttention(kind: RepositoryAttention): void {
    const attention = this.query.attention.includes(kind)
      ? this.query.attention.filter(value => value !== kind) : [...this.query.attention, kind];
    this.update({ attention, page: 0 });
  }

  toggleCriticality(criticality: Criticality): void {
    const criticalities = this.query.criticalities.includes(criticality)
      ? this.query.criticalities.filter(value => value !== criticality) : [...this.query.criticalities, criticality];
    this.update({ criticalities, page: 0 });
  }

  sortBy(sort: RepositorySort): void {
    // A new column sorts the way that shows the worst first; the same column flips.
    const ascending = sort === this.query.sort ? !this.query.ascending : sort === 'NAME';
    this.update({ sort, ascending, page: 0 });
  }

  ariaSort(sort: RepositorySort): string | null {
    return this.query.sort === sort ? (this.query.ascending ? 'ascending' : 'descending') : null;
  }

  get filtered(): boolean {
    const q = this.query;
    return !!q.search || q.teamIds.length > 0 || q.criticalities.length > 0 || q.attention.length > 0;
  }

  clearFilters(): void {
    this.update({ search: '', teamIds: [], criticalities: [], attention: [], page: 0 });
  }

  get pages(): number {
    return this.data ? Math.max(1, Math.ceil(this.data.total / this.query.size)) : 1;
  }

  // ── Selection and bulk actions ─────────────────────────────────────────
  isSelected(row: RepositoryRow): boolean {
    return this.selected.has(row.id);
  }

  toggle(row: RepositoryRow): void {
    if (this.selected.has(row.id)) {
      this.selected.delete(row.id);
    } else {
      this.selected.set(row.id, row);
    }
  }

  get allSelected(): boolean {
    return !!this.data?.items.length && this.data.items.every(row => this.selected.has(row.id));
  }

  toggleAll(): void {
    if (this.allSelected) {
      this.data?.items.forEach(row => this.selected.delete(row.id));
    } else {
      this.data?.items.forEach(row => this.selected.set(row.id, row));
    }
  }

  get selection(): RepositoryRow[] {
    return [...this.selected.values()];
  }

  scanSelected(): void {
    const rows = this.selection;
    this.busy = true;
    forkJoin(rows.map(row => this.repoService.runScan(row.id).pipe(catchError(() => of('failed')))))
      .subscribe(results => {
        this.busy = false;
        const failed = results.filter(result => result === 'failed').length;
        this.notice.emit(failed
          ? { color: 'danger', text: `${rows.length - failed} of ${rows.length} scans started; ${failed} could not start.` }
          : { color: 'success', text: `Scans started for ${rows.length} repositor${rows.length === 1 ? 'y' : 'ies'}.` });
        this.selected.clear();
        this.reload();
      });
  }

  setCriticality(criticality: Criticality): void {
    const rows = this.selection;
    this.busy = true;
    forkJoin(rows.map(row => this.criticalityService.changeRepository(row.id, criticality).pipe(catchError(() => of('failed')))))
      .subscribe(results => {
        this.busy = false;
        const failed = results.filter(result => result === 'failed').length;
        this.notice.emit(failed
          ? { color: 'danger', text: `The criticality of ${failed} repositor${failed === 1 ? 'y' : 'ies'} could not be changed.` }
          : { color: 'success', text: `Criticality set to ${criticalityLabel(criticality).toLowerCase()} for ${rows.length} repositor${rows.length === 1 ? 'y' : 'ies'}.` });
        this.selected.clear();
        this.reload();
      });
  }

  // ── Presentation ───────────────────────────────────────────────────────
  /** Names the colours of the bars in the rows. */
  get legendParts(): BarPart[] {
    return this.severityParts({ critical: 0, high: 0, medium: 0, low: 0 });
  }

  /** Bars share one scale, the largest backlog on the page, so that their lengths compare. */
  barWidth(row: RepositoryRow): number {
    const largest = Math.max(0, ...(this.data?.items ?? []).map(item => item.open));
    return largest && row.open ? Math.max(6, 100 * row.open / largest) : 100;
  }

  severityParts(row: Pick<RepositoryRow, 'critical' | 'high' | 'medium' | 'low'>): BarPart[] {
    const severity = this.theme.severity;
    return [
      { label: 'Critical', value: row.critical, color: severity.CRITICAL },
      { label: 'High', value: row.high, color: severity.HIGH },
      { label: 'Medium', value: row.medium, color: severity.MEDIUM },
      { label: 'Low and info', value: row.low, color: severity.LOW }
    ];
  }

  /** The 14-day backlog as an SVG polyline in a 64×20 box; days without a snapshot are left out. */
  sparkline(row: RepositoryRow): string {
    const values = row.trend;
    const known = values.filter((value): value is number => value !== null);
    if (known.length < 2) {
      return '';
    }
    const max = Math.max(...known, 1);
    return values.map((value, index) => value === null ? null
      : `${(index / (values.length - 1) * 62 + 1).toFixed(1)},${(19 - value / max * 17).toFixed(1)}`)
      .filter(point => point !== null).join(' ');
  }

  trendLabel(row: RepositoryRow): string {
    const known = row.trend.filter((value): value is number => value !== null);
    if (known.length < 2) {
      return 'No backlog history yet';
    }
    const change = known[known.length - 1] - known[0];
    return `Open findings over 14 days: ${known[0]} → ${known[known.length - 1]}` + (change ? ` (${change > 0 ? '+' : ''}${change})` : '');
  }

  scanLabel(status: ScanStatus): string {
    switch (status) {
      case 'SUCCESS': return 'ran, nothing critical or high';
      case 'WARNING': return 'ran, high findings';
      case 'DANGER': return 'ran, critical findings';
      case 'RUNNING': return 'running now';
      default: return 'not run';
    }
  }

  scansSummary(row: RepositoryRow): string {
    return SCANNERS.map(scanner => `${scanner.label}: ${this.scanLabel(row.scanners[scanner.key])}`).join(', ');
  }

  lastScan(row: RepositoryRow): string {
    if (row.daysSinceLastScan === null) {
      return 'Never';
    }
    return row.daysSinceLastScan === 0 ? 'Today' : row.daysSinceLastScan === 1 ? 'Yesterday' : `${row.daysSinceLastScan} days ago`;
  }

  date(value: string | null): string {
    return formatDate(value);
  }

  count(value: number): string {
    return formatCount(value);
  }

  criticalityLabel(criticality: string): string {
    return criticalityLabel(criticality);
  }

  host(url: string): string {
    return url.replace(/^https?:\/\//, '');
  }
}

function criticalityLabel(criticality: string): string {
  return criticality === 'HIGH' ? 'High criticality' : criticality === 'LOW' ? 'Low criticality' : 'Normal';
}

function readQuery(params: ParamMap): RepositoryQuery {
  const list = (key: string) => (params.get(key) ?? '').split(',').map(value => value.trim()).filter(Boolean);
  const sorts: RepositorySort[] = ['RISK', 'NAME', 'OPEN', 'CRITICAL', 'BREACHED', 'LAST_SCAN'];
  const sort = params.get('sort') as RepositorySort;
  return {
    ...DEFAULT_QUERY,
    search: params.get('q') ?? '',
    teamIds: list('team').map(Number).filter(id => Number.isInteger(id) && id > 0),
    criticalities: list('crit').filter(value => CRITICALITIES.includes(value as Criticality)) as Criticality[],
    attention: list('attn').filter(value => ATTENTION.some(kind => kind.key === value)) as RepositoryAttention[],
    sort: sorts.includes(sort) ? sort : 'RISK',
    ascending: params.get('asc') === 'true',
    page: Math.max(0, Number(params.get('page') ?? 0) || 0)
  };
}
