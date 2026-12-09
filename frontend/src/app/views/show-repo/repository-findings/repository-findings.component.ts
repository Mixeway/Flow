import {
  Component,
  DestroyRef,
  ElementRef,
  EventEmitter,
  HostListener,
  Input,
  OnChanges,
  OnInit,
  Output,
  SimpleChanges,
  ViewChild
} from '@angular/core';
import { NgClass, NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, ParamMap, Router } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, debounceTime, of, Subject, switchMap } from 'rxjs';
import * as XLSX from 'xlsx';
import { FindingGroup, RepositoryFinding } from '../../../model/repository-findings.models';
import { RepositoryListService } from '../../../service/RepositoryListService';
import { formatCount, formatDate } from '../../statistics/stats-format';
import { providerFileLink } from '../finding-links';

type StatusFilter = 'OPEN' | 'ALL' | 'NEW' | 'EXISTING' | 'SUPRESSED' | 'REMOVED';
type Quick = 'exploitable' | 'breached' | 'ai' | 'recent';
type Grouping = 'rule' | 'file' | 'component' | 'none';
type Sort = 'priority' | 'severity' | 'sla' | 'newest';

interface ListState {
  search: string;
  severities: string[];
  source: string;
  status: StatusFilter;
  quick: Quick[];
  group: Grouping;
  sort: Sort;
}

const DEFAULT_STATE: ListState = {
  search: '', severities: [], source: '', status: 'OPEN', quick: [], group: 'rule', sort: 'priority'
};

const SEVERITIES = ['CRITICAL', 'HIGH', 'MEDIUM', 'LOW', 'INFO'];
const SEVERITY_RANK: Record<string, number> = { CRITICAL: 5, HIGH: 4, MEDIUM: 3, LOW: 2, INFO: 1 };
const OPEN_STATUSES = ['NEW', 'EXISTING'];
const STATUS_RANK: Record<string, number> = { NEW: 4, EXISTING: 3, SUPRESSED: 2, REMOVED: 1 };
const AI_RANK: Record<string, number> = { TRUE_POSITIVE: 3, UNCERTAIN: 2, FALSE_POSITIVE: 1, NOT_VERIFIED: 0 };
const DAY = 86_400_000;
const PAGE = 50;

const SOURCES: { key: string; label: string }[] = [
  { key: 'SAST', label: 'SAST' }, { key: 'SCA', label: 'SCA' }, { key: 'SECRETS', label: 'Secrets' },
  { key: 'IAC', label: 'IaC' }, { key: 'DAST', label: 'DAST' }, { key: 'GITLAB_SCANNER', label: 'GitLab' }
];

const CLOUD_SOURCES: { key: string; label: string }[] = [
  { key: 'CLOUD_SCANNER', label: 'Findings' }, { key: 'CLOUD_ISSUE', label: 'Issues' }
];

const QUICK: { key: Quick; label: string; title: string }[] = [
  { key: 'exploitable', label: 'Exploitable', title: 'A known exploit, or an EPSS in the top 10%' },
  { key: 'breached', label: 'Past SLA', title: 'Open past the date its SLA set for fixing it' },
  { key: 'ai', label: 'Confirmed by AI', title: 'The AI verification judged it a true positive' },
  { key: 'recent', label: 'New in 7 days', title: 'First found in the last 7 days' }
];

/**
 * The findings of one branch, the ones to fix first at the top. One filter bar instead of filters in column
 * headers; quick filters for what needs attention; each row shows why it matters (exploit, EPSS, AI verdict, SLA)
 * and where it is (file and line, CWE). Rows group by rule or by file. The filters live in the address, so a view
 * can be shared. Keys: j/k move, Enter opens, x selects, / searches.
 */
@Component({
  selector: 'app-repository-findings',
  standalone: true,
  imports: [NgIf, NgFor, NgClass, FormsModule],
  templateUrl: './repository-findings.component.html'
})
export class RepositoryFindingsComponent implements OnInit, OnChanges {
  @Input() repoId = 0;
  /** repository lists one branch; team lists the default branch of each repository; cloud lists one subscription. */
  @Input() scope: 'repository' | 'team' | 'cloud' = 'repository';
  /** The team or subscription, when scope is not repository. */
  @Input() scopeId = 0;
  /** Cloud findings have no suppress action. */
  @Input() allowSuppress = true;
  @Input() repoData: any;
  /** The branch listed; the default branch when null. */
  @Input() branchId: number | null = null;
  @Input() branchName: string | null = null;
  @Input() jiraEnabled = false;
  /** Changes when findings changed elsewhere (suppressed, ticket created), so the list loads again. */
  @Input() refresh = 0;
  /** The details panel is open: the list's keys stay quiet. */
  @Input() paused = false;

  @Output() open = new EventEmitter<{ group: FindingGroup; groups: FindingGroup[]; index: number }>();
  @Output() branchChange = new EventEmitter<number>();
  @Output() suppress = new EventEmitter<number[]>();
  @Output() createTickets = new EventEmitter<number[]>();
  @Output() createTicketForGroup = new EventEmitter<number[]>();

  @ViewChild('searchBox') searchBox?: ElementRef<HTMLInputElement>;

  readonly severities = SEVERITIES;
  readonly quickFilters = QUICK;

  get sources(): { key: string; label: string }[] {
    return this.scope === 'cloud' ? CLOUD_SOURCES : SOURCES;
  }

  state: ListState = { ...DEFAULT_STATE };
  findings: RepositoryFinding[] = [];
  rows: FindingGroup[] = [];
  /** Counts of the findings the other filters leave, for the chips. */
  severityCounts: Record<string, number> = {};
  quickCounts: Record<Quick, number> = { exploitable: 0, breached: 0, ai: 0, recent: 0 };
  shown = PAGE;
  cursor = -1;
  selected = new Set<number>();
  loading = false;
  error = '';

  private readonly load$ = new Subject<void>();
  private readonly search$ = new Subject<string>();
  private loadedOnce = false;

  constructor(private repositoryListService: RepositoryListService, private route: ActivatedRoute,
              private router: Router, private host: ElementRef<HTMLElement>, private destroyRef: DestroyRef) {}

  ngOnInit(): void {
    this.load$.pipe(
      switchMap(() => {
        this.loading = true;
        return this.loadFindings().pipe(catchError(error => {
          const noun = this.scope === 'team' ? 'team' : this.scope === 'cloud' ? 'subscription' : 'repository';
          this.error = error?.status === 404 ? `This ${noun} is not available to you.` : 'The findings could not be loaded.';
          return of(null);
        }));
      }),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(findings => {
      this.loading = false;
      if (findings) {
        this.error = '';
        this.findings = findings;
        const known = new Set(findings.map(finding => finding.id));
        this.selected.forEach(id => known.has(id) || this.selected.delete(id));
        this.rebuild(false);
      }
    });
    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(params => {
      this.state = readState(params, this.scope);
      this.rebuild(true);
    });
    this.search$.pipe(debounceTime(250), takeUntilDestroyed(this.destroyRef)).subscribe(search => this.update({ search }));
    this.loadedOnce = true;
    this.load$.next();
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (this.loadedOnce && (changes['branchId'] || changes['refresh'] || changes['repoId'] || changes['scopeId'] || changes['scope'])) {
      this.load$.next();
    }
  }

  private loadFindings() {
    if (this.scope === 'team') {
      return this.repositoryListService.teamFindings(this.scopeId);
    }
    if (this.scope === 'cloud') {
      return this.repositoryListService.cloudFindings(this.scopeId);
    }
    return this.repositoryListService.findings(this.repoId, this.branchId);
  }

  // ─── Filters ─────────────────────────────────────────────────

  update(change: Partial<ListState>): void {
    const next = { ...this.state, ...change };
    this.router.navigate([], {
      relativeTo: this.route,
      queryParams: writeState(next, this.scope),
      queryParamsHandling: 'merge',
      replaceUrl: true
    });
  }

  searchChanged(search: string): void {
    this.search$.next(search);
  }

  toggleSeverity(severity: string): void {
    const severities = this.state.severities.includes(severity)
      ? this.state.severities.filter(s => s !== severity) : [...this.state.severities, severity];
    this.update({ severities });
  }

  toggleQuick(quick: Quick): void {
    const chosen = this.state.quick.includes(quick)
      ? this.state.quick.filter(q => q !== quick) : [...this.state.quick, quick];
    // Exploitable, past SLA and new findings are all open ones.
    this.update({ quick: chosen, status: chosen.length && this.state.status !== 'OPEN' ? 'OPEN' : this.state.status });
  }

  clearFilters(): void {
    this.update({ ...DEFAULT_STATE, group: this.state.group, sort: this.state.sort });
  }

  get filtered(): boolean {
    const s = this.state;
    return !!s.search || s.severities.length > 0 || !!s.source || s.status !== 'OPEN' || s.quick.length > 0;
  }

  get total(): number {
    return this.rows.reduce((sum, row) => sum + row.count, 0);
  }

  onBranchSelect(value: string): void {
    this.branchChange.emit(Number(value));
  }

  get branches(): { id: number; name: string; isDefault: boolean }[] {
    const defaultBranch = this.repoData?.defaultBranch;
    const others = (this.repoData?.branches || [])
      .filter((branch: any) => branch?.existsOnRemote === true && String(branch.id) !== String(defaultBranch?.id))
      .map((branch: any) => ({ id: branch.id, name: branch.name, isDefault: false }));
    return defaultBranch ? [{ id: defaultBranch.id, name: defaultBranch.name, isDefault: true }, ...others] : others;
  }

  get currentBranchId(): number | null {
    return this.branchId ?? this.repoData?.defaultBranch?.id ?? null;
  }

  // ─── Building the rows ──────────────────────────────────────

  private rebuild(resetPaging: boolean): void {
    const now = Date.now();
    const s = this.state;
    const search = s.search.trim().toLowerCase();

    const byStatus = this.findings.filter(finding => matchesStatus(finding, s.status));
    const bySearchAndSource = byStatus.filter(finding =>
      (!s.source || finding.source === s.source) && (!search || matchesSearch(finding, search)));
    const byQuick = bySearchAndSource.filter(finding => s.quick.every(quick => matchesQuick(finding, quick, now)));
    const kept = byQuick.filter(finding => !s.severities.length || s.severities.includes(finding.severity));

    this.severityCounts = {};
    for (const finding of byQuick) {
      this.severityCounts[finding.severity] = (this.severityCounts[finding.severity] ?? 0) + 1;
    }
    const forQuick = bySearchAndSource.filter(finding => !s.severities.length || s.severities.includes(finding.severity));
    for (const quick of QUICK) {
      this.quickCounts[quick.key] = forQuick.filter(finding => matchesQuick(finding, quick.key, now)).length;
    }

    this.rows = sortRows(group(kept, s.group, this.scope !== 'repository'), s.sort);
    if (resetPaging) {
      this.shown = PAGE;
      this.cursor = -1;
    } else {
      this.cursor = Math.min(this.cursor, this.rows.length - 1);
    }
  }

  get visibleRows(): FindingGroup[] {
    return this.rows.slice(0, this.shown);
  }

  showMore(): void {
    this.shown += PAGE;
  }

  // ─── Rows ────────────────────────────────────────────────────

  openRow(row: FindingGroup): void {
    const index = this.rows.findIndex(candidate => candidate.key === row.key);
    this.cursor = index;
    this.open.emit({ group: row, groups: this.rows, index });
  }

  onRowClick(row: FindingGroup, event: MouseEvent): void {
    if ((event.target as HTMLElement)?.closest('button, a, input, select, label')) {
      return;
    }
    this.openRow(row);
  }

  isSelected(row: FindingGroup): boolean {
    return row.ids.every(id => this.selected.has(id));
  }

  isPartlySelected(row: FindingGroup): boolean {
    return !this.isSelected(row) && row.ids.some(id => this.selected.has(id));
  }

  toggleRow(row: FindingGroup): void {
    const select = !this.isSelected(row);
    row.ids.forEach(id => select ? this.selected.add(id) : this.selected.delete(id));
  }

  get allVisibleSelected(): boolean {
    return this.visibleRows.length > 0 && this.visibleRows.every(row => this.isSelected(row));
  }

  toggleAllVisible(): void {
    const select = !this.allVisibleSelected;
    this.visibleRows.forEach(row => row.ids.forEach(id => select ? this.selected.add(id) : this.selected.delete(id)));
  }

  get selectedIds(): number[] {
    return [...this.selected];
  }

  suppressSelected(): void {
    this.suppress.emit(this.selectedIds);
    this.selected.clear();
  }

  ticketSelected(): void {
    this.createTickets.emit(this.selectedIds);
    this.selected.clear();
  }

  // ─── Keys ────────────────────────────────────────────────────

  @HostListener('document:keydown', ['$event'])
  onKey(event: KeyboardEvent): void {
    if (this.paused || event.metaKey || event.ctrlKey || event.altKey || !this.isShown()) {
      return;
    }
    const target = event.target as HTMLElement;
    if (target?.closest('input, textarea, select, [contenteditable="true"], .modal, .offcanvas')
      || event.key === 'Enter' && target?.closest('button, a')) {
      return;
    }
    const rows = this.visibleRows;
    switch (event.key) {
      case 'j':
        this.moveCursor(Math.min(this.cursor + 1, rows.length - 1));
        break;
      case 'k':
        this.moveCursor(Math.max(this.cursor - 1, 0));
        break;
      case 'Enter':
        if (rows[this.cursor]) {
          this.openRow(rows[this.cursor]);
        } else {
          return;
        }
        break;
      case 'x':
        if (rows[this.cursor]) {
          this.toggleRow(rows[this.cursor]);
        }
        break;
      case '/':
        this.searchBox?.nativeElement.focus();
        break;
      default:
        return;
    }
    event.preventDefault();
  }

  private moveCursor(index: number): void {
    if (index < 0) {
      return;
    }
    this.cursor = index;
    setTimeout(() => this.host.nativeElement.querySelector(`[data-row="${index}"]`)?.scrollIntoView({ block: 'nearest' }));
  }

  /** Only while the findings tab is the one shown. */
  private isShown(): boolean {
    return this.host.nativeElement.offsetParent !== null;
  }

  // ─── Cells ───────────────────────────────────────────────────

  severityLabel(severity: string): string {
    return severity ? severity.charAt(0) + severity.slice(1).toLowerCase() : '';
  }

  sourceLabel(source: string): string {
    return [...SOURCES, ...CLOUD_SOURCES].find(s => s.key === source)?.label ?? source?.replace('_', ' ');
  }

  statusLabel(status: string): string {
    return status === 'SUPRESSED' ? 'Suppressed' : status === 'REMOVED' ? 'Fixed' : status === 'NEW' ? 'New' : 'Open';
  }

  sla(row: FindingGroup): { state: 'none' | 'ok' | 'due' | 'over'; label: string; title: string } {
    if (!row.slaDue) {
      return OPEN_STATUSES.includes(row.status)
        ? { state: 'none', label: '–', title: 'No SLA for this severity' }
        : { state: 'none', label: '', title: '' };
    }
    const days = Math.ceil((new Date(row.slaDue).getTime() - Date.now()) / DAY);
    const due = formatDate(row.slaDue);
    if (days < 0) {
      return { state: 'over', label: `${-days} d over`, title: `Was due ${due}` };
    }
    if (days === 0) {
      return { state: 'due', label: 'Due today', title: `Due ${due}` };
    }
    return { state: days <= 7 ? 'due' : 'ok', label: `${days} d left`, title: `Due ${due}` };
  }

  ai(row: FindingGroup): { label: string; title: string; tone: string } | null {
    const confidence = row.aiConfidence != null ? ` · ${Math.round(row.aiConfidence * 100)}%` : '';
    switch (row.aiGrade) {
      case 'TRUE_POSITIVE':
        return { label: `AI: real${confidence}`, title: 'The AI verification judged it a true positive', tone: 'real' };
      case 'FALSE_POSITIVE':
        return { label: `AI: false positive${confidence}`, title: 'The AI verification judged it a false positive', tone: 'false' };
      case 'UNCERTAIN':
        return { label: 'AI: unsure', title: 'The AI verification could not decide', tone: 'unsure' };
      default:
        return null;
    }
  }

  exploitTitle(row: FindingGroup): string {
    const parts = [];
    if (row.exploitExists) {
      parts.push('A known exploit exists');
    }
    if (row.epssPercentile != null) {
      parts.push(`EPSS percentile ${Math.round(row.epssPercentile * 100)}`);
    }
    return parts.join(' · ');
  }

  epss(row: FindingGroup): string {
    return row.epssPercentile != null && row.epssPercentile > 0 ? `EPSS ${Math.round(row.epssPercentile * 100)}` : '';
  }

  date(value: string | null): string {
    return formatDate(value);
  }

  age(value: string | null): string {
    if (!value) {
      return '–';
    }
    const days = Math.floor((Date.now() - new Date(value).getTime()) / DAY);
    return days <= 0 ? 'today' : days < 60 ? `${days} d` : days < 730 ? `${Math.floor(days / 30)} mo` : `${Math.floor(days / 365)} y`;
  }

  count(value: number): string {
    return formatCount(value);
  }

  /** A link to the line in the provider, for one finding of a file. */
  fileLink(row: FindingGroup): string | null {
    return row.count === 1 ? providerFileLink(this.repoData, this.branchName, row.representative) : null;
  }

  trackRow(_: number, row: FindingGroup): string {
    return row.key;
  }

  // ─── Export ──────────────────────────────────────────────────

  export(onlySelected: boolean): void {
    const findings = this.rows.flatMap(row => row.instances).filter(finding => !onlySelected || this.selected.has(finding.id));
    if (!findings.length) {
      return;
    }
    const sheet = XLSX.utils.json_to_sheet(findings.map(finding => ({
      Priority: finding.priority,
      Severity: finding.severity,
      Name: finding.name,
      Repository: this.scope === 'repository' ? '' : (finding.assetName ?? ''),
      Location: finding.location,
      Source: finding.source,
      Status: this.statusLabel(finding.status),
      Exploitable: finding.exploitable ? 'yes' : '',
      'EPSS percentile': finding.epssPercentile != null ? Math.round(finding.epssPercentile * 100) : '',
      CWE: finding.cwes.map(cwe => `CWE-${cwe}`).join(', '),
      'AI verdict': finding.aiGrade && finding.aiGrade !== 'NOT_VERIFIED' ? finding.aiGrade : '',
      'SLA due': finding.slaDue ?? '',
      'First seen': finding.firstSeen,
      'Last seen': finding.lastSeen,
      'JIRA ticket': finding.jiraTicketKey ?? ''
    })));
    const book = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(book, sheet, onlySelected ? 'Selected' : 'Findings');
    const branch = this.scope === 'repository'
      ? (this.branchName || this.repoData?.defaultBranch?.name || 'branch').replace(/[^\w.-]+/g, '_')
      : this.scope;
    const name = (this.repoData?.name || this.scope).replace(/[^\w.-]+/g, '_');
    XLSX.writeFile(book, `findings_${name}_${branch}_${new Date().toISOString().slice(0, 10)}.xlsx`);
  }
}

// ─── Filtering, grouping and sorting ───────────────────────────

function matchesStatus(finding: RepositoryFinding, status: StatusFilter): boolean {
  return status === 'ALL' || (status === 'OPEN' ? OPEN_STATUSES.includes(finding.status) : finding.status === status);
}

function matchesSearch(finding: RepositoryFinding, search: string): boolean {
  return finding.name?.toLowerCase().includes(search) || finding.location?.toLowerCase().includes(search)
    || finding.assetName?.toLowerCase().includes(search)
    || finding.cwes.some(cwe => `cwe-${cwe}` === search || `cwe-${cwe}`.startsWith(search) && search.length > 4)
    || (finding.jiraTicketKey ?? '').toLowerCase().includes(search);
}

function matchesQuick(finding: RepositoryFinding, quick: Quick, now: number): boolean {
  const open = OPEN_STATUSES.includes(finding.status);
  switch (quick) {
    case 'exploitable':
      return open && finding.exploitable;
    case 'breached':
      return open && !!finding.slaDue && new Date(finding.slaDue).getTime() < now;
    case 'ai':
      return finding.aiGrade === 'TRUE_POSITIVE';
    case 'recent':
      return open && now - new Date(finding.firstSeen).getTime() <= 7 * DAY;
  }
}

/** " · line 38" for a file:line location, empty otherwise. */
function lineOf(location: string): string {
  const line = (location || '').match(/:(\d+)(:\d+)?$/);
  return line ? ` · line ${line[1]}` : '';
}

function fileOf(location: string): string {
  return (location || '').replace(/:\d+(:\d+)?$/, '');
}

function groupKey(finding: RepositoryFinding, grouping: Grouping, separateAssets: boolean): string {
  const asset = separateAssets ? `${finding.assetId ?? 0}:` : '';
  if (grouping === 'none') {
    return `one:${finding.id}`;
  }
  // One package upgrade fixes every vulnerability it carries, so for SCA the package is the unit of work either way.
  // Across repositories each package stays with its own repository.
  if (finding.source === 'SCA') {
    return `${asset}SCA:${(finding.location || '').trim()}`;
  }
  if (grouping === 'component') {
    return `${asset}component:${(finding.location || '').trim()}`;
  }
  return grouping === 'file'
    ? `${asset}file:${fileOf(finding.location)}`
    : `${asset}${finding.source}:${(finding.name || '').trim()}`;
}

function group(findings: RepositoryFinding[], grouping: Grouping, separateAssets = false): FindingGroup[] {
  const buckets = new Map<string, RepositoryFinding[]>();
  for (const finding of findings) {
    const key = groupKey(finding, grouping, separateAssets);
    const bucket = buckets.get(key);
    bucket ? bucket.push(finding) : buckets.set(key, [finding]);
  }
  const rows: FindingGroup[] = [];
  buckets.forEach((instances, key) => {
    const ordered = [...instances].sort((a, b) => b.priority - a.priority
      || (SEVERITY_RANK[b.severity] ?? 0) - (SEVERITY_RANK[a.severity] ?? 0));
    const first = ordered[0];
    const cloud = ordered.every(i => i.source === 'CLOUD_SCANNER' || i.source === 'CLOUD_ISSUE');
    const groupedBy: FindingGroup['groupedBy'] = grouping === 'none' ? 'none'
      : grouping === 'component' ? 'component'
      : first.source === 'SCA' ? 'package' : grouping === 'file' ? 'file' : 'rule';
    const label = groupedBy === 'package' || groupedBy === 'component' ? (first.location || first.name)
      : groupedBy === 'file' ? fileOf(first.location) || first.name : first.name;
    const distinct = unique(ordered.map(i => groupedBy === 'package' || groupedBy === 'file' || groupedBy === 'component' ? i.name : i.location));
    const many = groupedBy === 'package' ? 'vulnerabilities'
      : groupedBy === 'file' || groupedBy === 'component' ? 'findings'
      : cloud ? 'components' : 'locations';
    const openOnes = ordered.filter(i => OPEN_STATUSES.includes(i.status));
    const ai = ordered.reduce((best, i) => (AI_RANK[i.aiGrade ?? ''] ?? 0) > (AI_RANK[best.aiGrade ?? ''] ?? 0) ? i : best, first);
    rows.push({
      key,
      label,
      detail: groupedBy === 'none' ? first.location
        : distinct.length > 1 ? `${distinct.length} ${many}`
          : groupedBy === 'file' ? `${first.name}${lineOf(first.location)}` : distinct[0] ?? '',
      detailTooltip: distinct.join('\n'),
      groupedBy,
      source: first.source,
      severity: first.severity && ordered.reduce((worst, i) =>
        (SEVERITY_RANK[i.severity] ?? 0) > (SEVERITY_RANK[worst] ?? 0) ? i.severity : worst, first.severity),
      status: ordered.reduce((best, i) => (STATUS_RANK[i.status] ?? 0) > (STATUS_RANK[best] ?? 0) ? i.status : best, first.status),
      firstSeen: extreme(ordered.map(i => i.firstSeen), Math.min),
      lastSeen: extreme(ordered.map(i => i.lastSeen), Math.max),
      count: ordered.length,
      instances: ordered,
      representative: first,
      ids: ordered.map(i => i.id),
      priority: Math.round(ordered.reduce((sum, i) => sum + i.priority, 0) * 100) / 100,
      exploitable: openOnes.filter(i => i.exploitable).length,
      exploitExists: ordered.some(i => i.exploitExists),
      epssPercentile: ordered.reduce<number | null>((max, i) =>
        i.epssPercentile != null && (max == null || i.epssPercentile > max) ? i.epssPercentile : max, null),
      slaDue: extreme(openOnes.map(i => i.slaDue), Math.min),
      aiGrade: ai.aiGrade && ai.aiGrade !== 'NOT_VERIFIED' ? ai.aiGrade : null,
      aiConfidence: ai.aiGrade && ai.aiGrade !== 'NOT_VERIFIED' ? ai.aiConfidence : null,
      cwes: [...new Set(ordered.flatMap(i => i.cwes))].sort((a, b) => a - b),
      jiraKeys: unique(ordered.map(i => i.jiraTicketKey))
    });
  });
  return rows;
}

function sortRows(rows: FindingGroup[], sort: Sort): FindingGroup[] {
  const severity = (row: FindingGroup) => SEVERITY_RANK[row.severity] ?? 0;
  const time = (value: string | null, missing: number) => value ? new Date(value).getTime() : missing;
  const compare: Record<Sort, (a: FindingGroup, b: FindingGroup) => number> = {
    priority: (a, b) => b.priority - a.priority || severity(b) - severity(a) || b.count - a.count,
    severity: (a, b) => severity(b) - severity(a) || b.priority - a.priority,
    sla: (a, b) => time(a.slaDue, Infinity) - time(b.slaDue, Infinity) || b.priority - a.priority,
    newest: (a, b) => time(b.firstSeen, 0) - time(a.firstSeen, 0)
  };
  // Open rows come first whatever the order, so resolved ones never push them down.
  const open = (row: FindingGroup) => OPEN_STATUSES.includes(row.status) ? 0 : 1;
  return [...rows].sort((a, b) => open(a) - open(b) || compare[sort](a, b) || a.label.localeCompare(b.label));
}

function unique(values: (string | null | undefined)[]): string[] {
  return [...new Set(values.filter((value): value is string => !!value))];
}

function extreme(values: (string | null)[], pick: (...n: number[]) => number): string | null {
  const times = values.filter((v): v is string => !!v).map(v => new Date(v).getTime()).filter(t => !isNaN(t));
  return times.length ? new Date(pick(...times)).toISOString() : null;
}

// ─── The state in the address ──────────────────────────────────

function defaultGroup(scope: 'repository' | 'team' | 'cloud'): Grouping {
  return scope === 'cloud' ? 'component' : 'rule';
}

function readState(params: ParamMap, scope: 'repository' | 'team' | 'cloud'): ListState {
  const list = (name: string) => (params.get(name) || '').split(',').filter(Boolean);
  const pick = <T extends string>(value: string | null, allowed: readonly T[], fallback: T): T =>
    allowed.includes(value as T) ? value as T : fallback;
  let group = pick(params.get('group'), ['rule', 'file', 'component', 'none'] as const, defaultGroup(scope));
  if (scope === 'cloud' && group === 'file') {
    group = 'component';
  }
  if (scope !== 'cloud' && group === 'component') {
    group = 'file';
  }
  return {
    search: params.get('q') || '',
    severities: list('severity').map(s => s.toUpperCase()).filter(s => SEVERITIES.includes(s)),
    source: pick(params.get('source'), [...SOURCES, ...CLOUD_SOURCES].map(s => s.key), ''),
    status: pick(params.get('status')?.toUpperCase() ?? null, ['OPEN', 'ALL', 'NEW', 'EXISTING', 'SUPRESSED', 'REMOVED'] as const, 'OPEN'),
    quick: list('quick').filter((q): q is Quick => QUICK.some(k => k.key === q)),
    group,
    sort: pick(params.get('sort'), ['priority', 'severity', 'sla', 'newest'] as const, 'priority')
  };
}

/** Only what differs from the defaults goes in the address; null removes a parameter. */
function writeState(state: ListState, scope: 'repository' | 'team' | 'cloud'): Record<string, string | null> {
  return {
    q: state.search.trim() || null,
    severity: state.severities.length ? state.severities.join(',') : null,
    source: state.source || null,
    status: state.status !== 'OPEN' ? state.status.toLowerCase() : null,
    quick: state.quick.length ? state.quick.join(',') : null,
    group: state.group !== defaultGroup(scope) ? state.group : null,
    sort: state.sort !== 'priority' ? state.sort : null
  };
}
