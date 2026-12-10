import { Component, Input } from '@angular/core';
import { DatePipe, NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';

/** One scanner's counts on a single scan. Negative numbers mean that scanner did not run. */
export interface ScanCount {
  label: string;
  critical: number;
  high: number;
  medium?: number;
}

export interface ScanHistoryRow {
  at: string;
  place?: string;
  branch?: string;
  commit?: string;
  skipped: boolean;
  counts: ScanCount[];
}

const CODE_SOURCES: { label: string; key: string }[] = [
  { label: 'SAST', key: 'sast' },
  { label: 'SCA', key: 'sca' },
  { label: 'IaC', key: 'iac' },
  { label: 'Secrets', key: 'secrets' },
  { label: 'GitLab', key: 'gitlab' },
  { label: 'DAST', key: 'dast' }
];

/** A code-repository scan row, or a cloud scan row, as the history table shows it. */
export function toScanHistoryRow(row: any): ScanHistoryRow {
  if (row && (row.sastCritical !== undefined || row.scaCritical !== undefined)) {
    const counts = CODE_SOURCES.map(source => ({
      label: source.label,
      critical: numberOrZero(row[`${source.key}Critical`]),
      high: numberOrZero(row[`${source.key}High`]),
      medium: numberOrZero(row[`${source.key}Medium`])
    }));
    return {
      at: row.insertedDate,
      place: row.target || undefined,
      branch: row.codeRepoBranch?.name || undefined,
      commit: row.commitId || undefined,
      skipped: counts.some(count => count.critical < 0 || count.high < 0 || (count.medium ?? 0) < 0),
      counts
    };
  }
  return {
    at: row?.insertedDate,
    place: row?.target || undefined,
    skipped: false,
    counts: [{
      label: 'Findings',
      critical: numberOrZero(row?.criticalFindings),
      high: numberOrZero(row?.highFindings)
    }]
  };
}

function numberOrZero(value: unknown): number {
  return typeof value === 'number' ? value : 0;
}

@Component({
  selector: 'app-scan-history',
  standalone: true,
  imports: [NgIf, NgFor, DatePipe, FormsModule],
  template: `
    <div class="insights-ui scan-history">
      <div class="stats-loading" *ngIf="loading">Loading scans…</div>
      <ng-container *ngIf="!loading">
        <div class="repo-list-filters" *ngIf="rows.length">
          <input type="search" class="filter-input repo-search" placeholder="Search by place, branch or commit"
                 aria-label="Search scans" [(ngModel)]="query">
        </div>
        <div class="stats-empty" *ngIf="!rows.length">No scans yet.</div>
        <div class="stats-empty" *ngIf="rows.length && !visible.length">No scan matches this search.</div>
        <div class="table-scroll" *ngIf="visible.length">
          <table class="stats-table">
            <thead>
            <tr>
              <th>When</th>
              <th *ngIf="showPlace">Where</th>
              <th *ngIf="showBranch">Branch</th>
              <th *ngIf="showCommit">Commit</th>
              <th>Results</th>
            </tr>
            </thead>
            <tbody>
            <tr *ngFor="let row of visible">
              <td>{{ row.at | date:'medium' }}</td>
              <td *ngIf="showPlace">{{ row.place || '–' }}</td>
              <td *ngIf="showBranch" class="muted">{{ row.branch || '–' }}</td>
              <td *ngIf="showCommit"><code class="commit-id" *ngIf="row.commit; else noCommit">{{ row.commit }}</code>
                <ng-template #noCommit><span class="muted">–</span></ng-template>
              </td>
              <td>
                <span class="muted" *ngIf="row.skipped">Not performed</span>
                <span class="scan-results" *ngIf="!row.skipped">
                  <ng-container *ngFor="let count of row.counts">
                    <span class="scan-source" *ngIf="hasFindings(count)">
                      <span class="scan-source-name">{{ count.label }}</span>
                      <span class="severity-tag severity-critical" *ngIf="count.critical > 0">{{ count.critical }}</span>
                      <span class="severity-tag severity-high" *ngIf="count.high > 0">{{ count.high }}</span>
                      <span class="severity-tag severity-medium" *ngIf="(count.medium ?? 0) > 0">{{ count.medium }}</span>
                    </span>
                  </ng-container>
                  <span class="muted" *ngIf="!anyFindings(row)">None</span>
                </span>
              </td>
            </tr>
            </tbody>
          </table>
        </div>
        <div class="findings-footer" *ngIf="matched.length > shown">
          <button type="button" class="view-toggle" (click)="shown = shown + page">Show more</button>
        </div>
      </ng-container>
    </div>
  `
})
export class ScanHistoryComponent {
  @Input() rows: any[] = [];
  @Input() loading = false;

  query = '';
  shown = 20;
  readonly page = 20;

  get history(): ScanHistoryRow[] {
    return (this.rows || []).map(toScanHistoryRow)
      .sort((a, b) => (b.at || '').localeCompare(a.at || ''));
  }

  get matched(): ScanHistoryRow[] {
    const term = this.query.trim().toLowerCase();
    if (!term) {
      return this.history;
    }
    return this.history.filter(row =>
      (row.place || '').toLowerCase().includes(term)
      || (row.branch || '').toLowerCase().includes(term)
      || (row.commit || '').toLowerCase().includes(term));
  }

  get visible(): ScanHistoryRow[] {
    return this.matched.slice(0, this.shown);
  }

  get showPlace(): boolean {
    return this.history.some(row => !!row.place);
  }

  get showBranch(): boolean {
    return this.history.some(row => !!row.branch);
  }

  get showCommit(): boolean {
    return this.history.some(row => !!row.commit);
  }

  hasFindings(count: ScanCount): boolean {
    return count.critical > 0 || count.high > 0 || (count.medium ?? 0) > 0;
  }

  anyFindings(row: ScanHistoryRow): boolean {
    return row.counts.some(count => this.hasFindings(count));
  }
}
