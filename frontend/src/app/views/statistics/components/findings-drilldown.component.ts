import { Component, EventEmitter, Input, OnChanges, Output } from '@angular/core';
import { NgClass, NgFor, NgIf } from '@angular/common';
import { RouterLink } from '@angular/router';
import {
  ButtonCloseDirective,
  ModalBodyComponent,
  ModalComponent,
  ModalFooterComponent,
  ModalHeaderComponent,
  ModalTitleDirective,
  SpinnerComponent
} from '@coreui/angular';
import { DrillDown, FindingsPage } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { formatCount, formatDate, humanize } from '../stats-format';
import { saveFile } from '../stats-download';

/** The findings behind a number of the statistics, a page at a time, with the filters that number was counted with. */
@Component({
  selector: 'app-findings-drilldown',
  standalone: true,
  imports: [NgIf, NgFor, NgClass, RouterLink, ModalComponent, ModalHeaderComponent, ModalTitleDirective,
    ModalBodyComponent, ModalFooterComponent, ButtonCloseDirective, SpinnerComponent],
  template: `
    <c-modal size="xl" alignment="center" scrollable [visible]="!!drill" (visibleChange)="!$event && closed.emit()">
      <c-modal-header>
        <h5 cModalTitle>{{ drill?.title }}</h5>
        <button cButtonClose (click)="closed.emit()" aria-label="Close"></button>
      </c-modal-header>
      <c-modal-body class="stats-drilldown">
        <p class="drill-summary" *ngIf="page">{{ count(page.total) }} finding{{ page.total === 1 ? '' : 's' }}</p>
        <div class="stats-error" *ngIf="error">{{ error }}</div>
        <div class="table-scroll" [class.refreshing]="loading">
          <table class="stats-table" *ngIf="page">
            <thead>
            <tr>
              <th>Severity</th>
              <th>Vulnerability</th>
              <th>{{ drill?.filter?.assetType === 'CLOUD' ? 'Subscription' : 'Repository' }}</th>
              <th>Branch</th>
              <th>Source</th>
              <th>Status</th>
              <th>First found</th>
              <th class="num">Age</th>
              <th>SLA due</th>
            </tr>
            </thead>
            <tbody>
            <tr *ngFor="let row of page.items">
              <td><span class="severity-tag" [ngClass]="'severity-' + row.severity.toLowerCase()">{{ label(row.severity) }}</span></td>
              <td class="wrap"><span class="strong">{{ row.vulnerability }}</span><br><span class="muted small">{{ row.location }}</span></td>
              <td><a [routerLink]="[drill?.filter?.assetType === 'CLOUD' ? '/show-cloud-subscription' : '/show-repo', row.repositoryId]" (click)="closed.emit()">{{ row.repositoryName }}</a><br><span class="muted small">{{ row.teamName }}</span></td>
              <td class="muted">{{ row.branchName }}</td>
              <td>{{ label(row.source) }}</td>
              <td>{{ status(row) }}</td>
              <td>{{ date(row.firstSeen) }}</td>
              <td class="num">{{ row.ageDays }} d</td>
              <td>{{ date(row.slaDue) }}</td>
            </tr>
            <tr *ngIf="!page.items.length">
              <td colspan="9" class="stats-empty">No findings.</td>
            </tr>
            </tbody>
          </table>
          <div class="stats-loading" *ngIf="loading && !page"><c-spinner size="sm"></c-spinner></div>
        </div>
      </c-modal-body>
      <c-modal-footer class="stats-drilldown" *ngIf="page">
        <button type="button" class="view-toggle" [disabled]="!page.total || exporting" (click)="export()"
                title="Every finding of the list, up to 10,000">{{ exporting ? 'Exporting…' : 'Export CSV' }}</button>
        <span class="footer-spacer"></span>
        <ng-container *ngIf="pages > 1">
          <span class="muted">Page {{ pageIndex + 1 }} of {{ pages }}</span>
          <button type="button" class="view-toggle" [disabled]="pageIndex === 0 || loading" (click)="load(pageIndex - 1)">Previous</button>
          <button type="button" class="view-toggle" [disabled]="pageIndex + 1 >= pages || loading" (click)="load(pageIndex + 1)">Next</button>
        </ng-container>
      </c-modal-footer>
    </c-modal>
  `
})
export class FindingsDrilldownComponent implements OnChanges {
  private static readonly PAGE_SIZE = 50;

  @Input() drill: DrillDown | null = null;
  @Output() closed = new EventEmitter<void>();

  page: FindingsPage | null = null;
  pageIndex = 0;
  loading = false;
  exporting = false;
  error = '';

  constructor(private statsService: StatsV2Service) {}

  get pages(): number {
    return this.page ? Math.ceil(this.page.total / FindingsDrilldownComponent.PAGE_SIZE) : 0;
  }

  ngOnChanges(): void {
    this.page = null;
    if (this.drill) {
      this.load(0);
    }
  }

  load(pageIndex: number): void {
    const drill = this.drill;
    if (!drill) {
      return;
    }
    this.loading = true;
    this.error = '';
    this.statsService.findings(drill, pageIndex, FindingsDrilldownComponent.PAGE_SIZE).subscribe({
      next: page => {
        if (drill === this.drill) {
          this.page = page;
          this.pageIndex = pageIndex;
          this.loading = false;
        }
      },
      error: () => {
        this.error = 'The findings could not be loaded.';
        this.loading = false;
      }
    });
  }

  export(): void {
    const drill = this.drill;
    if (!drill) {
      return;
    }
    this.exporting = true;
    this.statsService.findingsCsv(drill).subscribe({
      next: blob => {
        saveFile(blob, `findings-${drill.metric.toLowerCase()}.csv`);
        this.exporting = false;
      },
      error: () => {
        this.error = 'The findings could not be exported.';
        this.exporting = false;
      }
    });
  }

  label(value: string): string {
    return humanize(value);
  }

  date(value: string | null): string {
    return formatDate(value);
  }

  count(value: number): string {
    return formatCount(value);
  }

  status(row: { status: string; suppressedReason: string | null; resolvedAt: string | null }): string {
    if (row.status === 'SUPRESSED') {
      return `Suppressed${row.suppressedReason ? ' (' + humanize(row.suppressedReason) + ')' : ''}`;
    }
    if (row.status === 'REMOVED') {
      return `Fixed ${formatDate(row.resolvedAt)}`;
    }
    return humanize(row.status);
  }
}
