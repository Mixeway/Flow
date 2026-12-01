import { Component, EventEmitter, Input, Output } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { RouterLink } from '@angular/router';
import { BreakdownDimension, BreakdownRow, BreakdownSort, CRITICALITIES, Criticality, OWASP_CATEGORIES } from '../../../model/stats-v2.models';
import { StatsTheme } from '../stats-theme';
import { formatCount, formatDays, humanize } from '../stats-format';
import { BarPart, SegmentedBarComponent } from './segmented-bar.component';

interface Column {
  label: string;
  sort?: BreakdownSort;
  title: string;
}

/**
 * A ranking from /breakdown: one row per team, repository, vulnerability or component. Sorting asks the server
 * again, so the top rows are the top of everything in scope, not of what was loaded. Clicking a count opens the
 * findings behind it; clicking a team or repository name narrows the page to it.
 */
@Component({
  selector: 'app-ranking-table',
  standalone: true,
  imports: [NgFor, NgIf, RouterLink, SegmentedBarComponent],
  template: `
    <div class="table-scroll">
      <table class="stats-table">
        <thead>
        <tr>
          <th>{{ nameLabel }}</th>
          <th *ngIf="showTeam">Team</th>
          <th class="bar-col">Open by severity</th>
          <th *ngFor="let column of columns" class="num"
              [attr.aria-sort]="column.sort === sort ? 'descending' : null">
            <button type="button" class="sort-button" *ngIf="column.sort; else plain" [class.active]="column.sort === sort"
                    [title]="column.title" (click)="sortChange.emit(column.sort)">
              {{ column.label }}<span class="sort-mark" *ngIf="column.sort === sort">▼</span>
            </button>
            <ng-template #plain><span [title]="column.title">{{ column.label }}</span></ng-template>
          </th>
        </tr>
        </thead>
        <tbody>
        <tr *ngFor="let row of rows">
          <td class="name-cell">
            <button type="button" class="link-button" *ngIf="narrowable; else label" (click)="narrow.emit(row)"
                    [title]="'Show the statistics of ' + row.label">{{ name(row) }}</button>
            <ng-template #label><span [title]="name(row)">{{ name(row) }}</span></ng-template>
            <a class="row-link" *ngIf="dimension === 'REPOSITORY'" [routerLink]="[cloud ? '/show-cloud-subscription' : '/show-repo', row.key]"
               [title]="cloud ? 'Open the subscription' : 'Open the repository'">↗</a>
            <ng-container *ngIf="dimension === 'REPOSITORY'">
              <select *ngIf="canSetCriticality; else criticalityTag" class="criticality-select"
                      [attr.aria-label]="'Criticality of ' + row.label"
                      (change)="criticalityChange.emit({ row: row, criticality: $any($event.target).value })">
                <option *ngFor="let criticality of criticalities" [value]="criticality"
                        [selected]="criticality === (row.criticality ?? 'NORMAL')">{{ criticalityLabel(criticality) }}</option>
              </select>
              <ng-template #criticalityTag>
                <span class="muted small owasp-tag" *ngIf="row.criticality && row.criticality !== 'NORMAL'"
                      title="Criticality">{{ criticalityLabel(row.criticality) }}</span>
              </ng-template>
            </ng-container>
            <span class="muted small owasp-tag" *ngIf="dimension === 'CWE' && row.owaspCategory"
                  [title]="owaspName(row.owaspCategory)">{{ row.owaspCategory }}</span>
          </td>
          <td *ngIf="showTeam" class="muted">{{ row.teamName }}</td>
          <td class="bar-col"><app-segmented-bar [parts]="severityParts(row)" [name]="'Open findings of ' + row.label"></app-segmented-bar></td>
          <td class="num">
            <button type="button" class="count-button" [disabled]="!row.open" (click)="drill.emit({ row: row, metric: 'OPEN' })">{{ count(row.open) }}</button>
          </td>
          <td class="num">{{ count(row.critical) }}</td>
          <td class="num">{{ count(row.high) }}</td>
          <td class="num">
            <button type="button" class="count-button" [disabled]="!row.exploitable" (click)="drill.emit({ row: row, metric: 'EXPLOITABLE' })">{{ count(row.exploitable) }}</button>
          </td>
          <td class="num">
            <button type="button" class="count-button" [disabled]="!row.breached" (click)="drill.emit({ row: row, metric: 'BREACHED' })">{{ count(row.breached) }}</button>
          </td>
          <td class="num" *ngIf="showsAffected">{{ count(row.affectedRepositories) }}</td>
          <td class="num strong">{{ row.riskScore }}</td>
          <td class="num">
            <button type="button" class="count-button" [disabled]="!row.introduced" (click)="drill.emit({ row: row, metric: 'INTRODUCED' })">{{ count(row.introduced) }}</button>
          </td>
          <td class="num">
            <button type="button" class="count-button" [disabled]="!row.fixed" (click)="drill.emit({ row: row, metric: 'FIXED' })">{{ count(row.fixed) }}</button>
          </td>
          <td class="num">{{ days(row.mttrDays) }}</td>
        </tr>
        <tr *ngIf="!rows.length">
          <td [attr.colspan]="columns.length + (showTeam ? 3 : 2)" class="stats-empty">{{ emptyText }}</td>
        </tr>
        </tbody>
      </table>
    </div>
  `
})
export class RankingTableComponent {
  @Input() rows: BreakdownRow[] = [];
  @Input() dimension: BreakdownDimension = 'REPOSITORY';
  @Input() sort: BreakdownSort = 'RISK';
  @Input() theme!: StatsTheme;
  @Input() nameLabel = 'Name';
  @Input() showTeam = false;
  /** Whether clicking a name narrows the page to that team or repository. */
  @Input() narrowable = false;
  @Input() emptyText = 'Nothing to rank for these filters.';
  /** The rows of the REPOSITORY dimension are cloud subscriptions. */
  @Input() cloud = false;
  /** Offer to change the criticality of a repository; the server checks who may. */
  @Input() canSetCriticality = false;
  @Output() criticalityChange = new EventEmitter<{ row: BreakdownRow; criticality: Criticality }>();

  readonly criticalities = CRITICALITIES;
  @Output() sortChange = new EventEmitter<BreakdownSort>();
  @Output() drill = new EventEmitter<{ row: BreakdownRow; metric: 'OPEN' | 'EXPLOITABLE' | 'BREACHED' | 'INTRODUCED' | 'FIXED' }>();
  @Output() narrow = new EventEmitter<BreakdownRow>();

  get columns(): Column[] {
    const columns: Column[] = [
      { label: 'Open', sort: 'OPEN', title: 'Open findings now' },
      { label: 'Critical', sort: 'CRITICAL', title: 'Open critical findings' },
      { label: 'High', title: 'Open high findings' },
      { label: 'Exploitable', sort: 'EXPLOITABLE', title: 'Open findings with a known exploit or a high EPSS' },
      { label: 'Past SLA', sort: 'BREACHED', title: 'Open findings past their SLA' }
    ];
    if (this.showsAffected) {
      columns.push({ label: this.cloud ? 'Subscr.' : 'Repos', sort: 'REPOSITORIES',
        title: this.cloud ? 'Subscriptions with an open finding' : 'Repositories with an open finding' });
    }
    columns.push(
      { label: 'Risk', sort: 'RISK', title: 'Risk score: severity weight (10/5/2/0.5) × 2 when exploitable × 1.5 when past SLA, summed over open findings' },
      { label: 'New', sort: 'INTRODUCED', title: 'First found in the period' },
      { label: 'Fixed', sort: 'FIXED', title: 'Fixed in the period' },
      { label: 'MTTR', sort: 'MTTR', title: 'Mean days to fix, of the findings fixed in the period' });
    return columns;
  }

  get showsAffected(): boolean {
    return ['VULNERABILITY', 'COMPONENT', 'CWE', 'OWASP'].includes(this.dimension);
  }

  name(row: BreakdownRow): string {
    if (this.dimension === 'OWASP') {
      return row.key === 'NONE' ? OWASP_CATEGORIES['NONE'] : `${row.key} ${OWASP_CATEGORIES[row.key] ?? ''}`;
    }
    return this.dimension === 'SOURCE' || this.dimension === 'SEVERITY' ? humanize(row.label) : row.label;
  }

  criticalityLabel(criticality: string): string {
    return criticality === 'HIGH' ? 'High criticality' : criticality === 'LOW' ? 'Low criticality' : 'Normal';
  }

  owaspName(category: string): string {
    return `OWASP ${category} ${OWASP_CATEGORIES[category] ?? ''}`;
  }

  severityParts(row: BreakdownRow): BarPart[] {
    const severity = this.theme.severity;
    return [
      { label: 'Critical', value: row.critical, color: severity.CRITICAL },
      { label: 'High', value: row.high, color: severity.HIGH },
      { label: 'Medium', value: row.medium, color: severity.MEDIUM },
      { label: 'Low and info', value: row.low, color: severity.LOW }
    ];
  }

  count(value: number): string {
    return formatCount(value);
  }

  days(value: number | null): string {
    return formatDays(value);
  }
}
