import { Component, DestroyRef, EventEmitter, Input, OnChanges, OnInit, Output, SimpleChanges } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { catchError, of, Subject, switchMap } from 'rxjs';
import { BreakdownRow, StatsFilter } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { currentTheme, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { formatCount } from '../../statistics/stats-format';
import { isoDay } from '../../statistics/components/filter-bar.component';
import { BarPart, SegmentedBarComponent } from '../../statistics/components/segmented-bar.component';

interface Dependency {
  id: string;
  name: string;
  version: string;
  /** What kind of package it is, as the SBOM says (java-archive, npm, …). */
  type: string | null;
  vulnerable: BreakdownRow | null;
}

const PAGE = 50;

/**
 * The open-source components of the repository, the ones with open vulnerabilities first and riskiest on top, then
 * the rest of the inventory. A vulnerable component leads to its findings: upgrading it fixes them all.
 */
@Component({
  selector: 'app-repository-dependencies',
  host: { style: 'display: block' },
  standalone: true,
  imports: [NgIf, NgFor, FormsModule, SegmentedBarComponent],
  template: `
    <div class="insights-ui repo-dependencies">
      <div class="repo-list-filters">
        <input type="search" class="filter-input repo-search" placeholder="Search package or version"
               aria-label="Search components" [(ngModel)]="search" (ngModelChange)="shown = page">
        <div class="chip-group" role="group" aria-label="Show">
          <button type="button" class="chip" [class.active]="onlyVulnerable" [attr.aria-pressed]="onlyVulnerable"
                  (click)="onlyVulnerable = true; shown = page">With open vulnerabilities <span class="chip-count">{{ vulnerableCount }}</span></button>
          <button type="button" class="chip" [class.active]="!onlyVulnerable" [attr.aria-pressed]="!onlyVulnerable"
                  (click)="onlyVulnerable = false; shown = page">All components <span class="chip-count">{{ dependencies.length }}</span></button>
        </div>
        <app-segmented-bar class="severity-legend" [parts]="legendParts" [legend]="true" [legendOnly]="true"></app-segmented-bar>
      </div>

      <div class="stats-error" *ngIf="error">{{ error }}</div>

      <div class="table-scroll">
        <table class="stats-table repo-table">
          <thead>
          <tr>
            <th>Component</th>
            <th>Version</th>
            <th class="num" title="Severity weight × 2 when exploitable × 1.5 when past SLA × repository criticality">Risk</th>
            <th class="bar-col">Open vulnerabilities</th>
            <th class="num">Past SLA</th>
            <th></th>
          </tr>
          </thead>
          <tbody>
          <tr *ngFor="let dependency of visible">
            <td class="repo-cell">
              <span class="strong">{{ dependency.name }}</span>
              <div class="muted small" *ngIf="dependency.type">{{ dependency.type }}</div>
            </td>
            <td><code>{{ dependency.version }}</code></td>
            <ng-container *ngIf="dependency.vulnerable as row; else clean">
              <td class="num strong">{{ row.riskScore }}</td>
              <td class="bar-col">
                <span class="bar-scale" [style.width.%]="barWidth(row)">
                  <app-segmented-bar [parts]="severityParts(row)" [name]="'Open vulnerabilities of ' + dependency.name"></app-segmented-bar>
                </span>
                <span class="open-counts">
                  <span class="severity-tag severity-critical" *ngIf="row.critical">{{ row.critical }} critical</span>
                  <span class="severity-tag severity-high" *ngIf="row.high">{{ row.high }} high</span>
                  <span class="muted">{{ row.open }} open</span>
                  <span class="exploit-flag inline" *ngIf="row.exploitable" title="With a known exploit or a high EPSS">⚑ {{ row.exploitable }} exploitable</span>
                </span>
              </td>
              <td class="num"><span [class.breached]="row.breached > 0">{{ row.breached || '–' }}</span></td>
              <td><button type="button" class="link-button small" (click)="showFindings.emit(dependency.name + ':' + dependency.version)">
                Findings →</button></td>
            </ng-container>
            <ng-template #clean>
              <td class="num muted">–</td>
              <td class="muted small" colspan="3">No open vulnerabilities</td>
            </ng-template>
          </tr>
          <tr *ngIf="!loading && !visible.length">
            <td colspan="6" class="stats-empty">
              {{ !dependencies.length ? 'No components found yet. They are listed after an SCA scan or an SBOM upload.'
                : search ? 'No component matches this search.' : 'No component has open vulnerabilities.' }}
            </td>
          </tr>
          </tbody>
        </table>
        <div class="stats-loading" *ngIf="loading && !dependencies.length">Loading the components…</div>
      </div>

      <div class="findings-footer">
        <span class="muted small">{{ count(filtered.length) }} components</span>
        <button type="button" class="view-toggle" *ngIf="filtered.length > shown" (click)="shown = shown + page">Show more</button>
      </div>
    </div>
  `
})
export class RepositoryDependenciesComponent implements OnInit, OnChanges {
  @Input() repoId = 0;
  /** The components the last SCA scan or SBOM found, as the repository page loads them. */
  @Input() components: any[] = [];
  /** Changes when findings changed, so the counts load again. */
  @Input() refresh = 0;
  /** List the findings of a component, given as the name:version their location holds. */
  @Output() showFindings = new EventEmitter<string>();

  readonly page = PAGE;
  search = '';
  onlyVulnerable = true;
  shown = PAGE;
  dependencies: Dependency[] = [];
  loading = false;
  error = '';
  theme: StatsTheme = currentTheme();

  private rows: BreakdownRow[] = [];
  private readonly load$ = new Subject<void>();

  constructor(private statsService: StatsV2Service, private destroyRef: DestroyRef) {}

  ngOnInit(): void {
    this.load$.pipe(
      switchMap(() => {
        this.loading = true;
        return this.statsService.breakdown(this.filter(), 'COMPONENT', 'RISK', 500).pipe(catchError(() => {
          this.error = 'The vulnerabilities of the components could not be loaded.';
          return of(null);
        }));
      }),
      takeUntilDestroyed(this.destroyRef)
    ).subscribe(rows => {
      this.loading = false;
      if (rows) {
        this.error = '';
        this.rows = rows.filter(row => row.open > 0);
        this.merge();
      }
    });
    const stop = onThemeChange(() => this.theme = currentTheme());
    this.destroyRef.onDestroy(stop);
    this.load$.next();
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['components']) {
      this.merge();
    }
    if (changes['refresh'] && !changes['refresh'].firstChange) {
      this.load$.next();
    }
  }

  /** Vulnerable components first, riskiest on top; the rest of the inventory by name. */
  private merge(): void {
    const byId = new Map<string, any>((this.components ?? []).map(component => [String(component.id), component]));
    const vulnerable: Dependency[] = this.rows.map(row => {
      const component = byId.get(row.key);
      const parsed = parseLabel(row.label);
      return {
        id: row.key,
        name: component?.name ?? parsed.name,
        version: component?.version ?? parsed.version,
        type: component?.groupid ?? parsed.type,
        vulnerable: row
      };
    });
    const seen = new Set(vulnerable.map(dependency => dependency.id));
    const rest: Dependency[] = (this.components ?? [])
      .filter(component => !seen.has(String(component.id)))
      .map(component => ({ id: String(component.id), name: component.name, version: component.version,
        type: component.groupid || null, vulnerable: null }))
      .sort((a, b) => (a.name || '').localeCompare(b.name || ''));
    this.dependencies = [...vulnerable, ...rest];
  }

  private filter(): StatsFilter {
    const today = isoDay(new Date());
    return {
      from: today, to: today, teamIds: [], repoIds: [this.repoId], branch: 'DEFAULT', sources: ['SCA'], severities: [],
      exploitableOnly: false, assetType: 'CODE', subscriptionIds: [], criticalities: []
    };
  }

  get vulnerableCount(): number {
    return this.dependencies.filter(dependency => dependency.vulnerable).length;
  }

  get filtered(): Dependency[] {
    const search = this.search.trim().toLowerCase();
    return this.dependencies.filter(dependency => (!this.onlyVulnerable || dependency.vulnerable)
      && (!search || `${dependency.name} ${dependency.version} ${dependency.type ?? ''}`.toLowerCase().includes(search)));
  }

  get visible(): Dependency[] {
    return this.filtered.slice(0, this.shown);
  }

  severityParts(row: BreakdownRow): BarPart[] {
    const color = this.theme.severity;
    return [
      { label: 'Critical', value: row.critical, color: color.CRITICAL },
      { label: 'High', value: row.high, color: color.HIGH },
      { label: 'Medium', value: row.medium, color: color.MEDIUM },
      { label: 'Low and info', value: row.low, color: color.LOW }
    ];
  }

  get legendParts(): BarPart[] {
    const color = this.theme.severity;
    return [
      { label: 'Critical', value: 0, color: color.CRITICAL }, { label: 'High', value: 0, color: color.HIGH },
      { label: 'Medium', value: 0, color: color.MEDIUM }, { label: 'Low and info', value: 0, color: color.LOW }
    ];
  }

  /** Bars share one scale, the component with the most open vulnerabilities filling the column. */
  barWidth(row: BreakdownRow): number {
    const most = Math.max(1, ...this.rows.map(candidate => candidate.open));
    return Math.max(6, row.open / most * 100);
  }

  count(value: number): string {
    return formatCount(value);
  }
}

/** "type:name@version", as the statistics label a component; the type may be missing. */
function parseLabel(label: string | null): { name: string; version: string; type: string | null } {
  const value = label ?? '';
  const at = value.lastIndexOf('@');
  const head = at >= 0 ? value.slice(0, at) : value;
  const colon = head.indexOf(':');
  return {
    type: colon >= 0 ? head.slice(0, colon) || null : null,
    name: colon >= 0 ? head.slice(colon + 1) : head,
    version: at >= 0 ? value.slice(at + 1) : ''
  };
}
