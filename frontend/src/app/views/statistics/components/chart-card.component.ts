import { Component, Input } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { ChartjsComponent } from '@coreui/angular-chartjs';
import type { ChartData, ChartOptions, ChartType } from 'chart.js';
import { formatCount } from '../stats-format';

/**
 * A chart in a card, with its table view one click away: the same labels and series as rows and columns, so no
 * value is only readable from a tooltip. A chart with nothing but zeros shows the empty text instead.
 */
@Component({
  selector: 'app-chart-card',
  standalone: true,
  imports: [NgIf, NgFor, ChartjsComponent],
  template: `
    <section class="stats-card">
      <header class="stats-card-header">
        <div>
          <h3>{{ title }}</h3>
          <p class="stats-card-subtitle" *ngIf="subtitle">{{ subtitle }}</p>
        </div>
        <div class="stats-card-actions">
          <ng-content select="[card-actions]"></ng-content>
          <button type="button" class="view-toggle" *ngIf="hasData" (click)="showTable = !showTable"
                  [attr.aria-pressed]="showTable">{{ showTable ? 'Chart' : 'Table' }}</button>
        </div>
      </header>
      <div class="stats-card-body" [style.min-height.px]="height">
        <div class="chart-box" *ngIf="hasData && !showTable" [style.height.px]="height">
          <c-chart [type]="type" [data]="data!" [options]="options" [height]="height"></c-chart>
        </div>
        <div class="table-scroll" *ngIf="hasData && showTable" [style.max-height.px]="height + 40">
          <table class="stats-table compact">
            <thead>
            <tr>
              <th>{{ categoryLabel }}</th>
              <th class="num" *ngFor="let dataset of data!.datasets">{{ dataset.label }}</th>
            </tr>
            </thead>
            <tbody>
            <tr *ngFor="let label of labels; let i = index">
              <td>{{ label }}</td>
              <td class="num" *ngFor="let dataset of data!.datasets">{{ cell(dataset.data[i]) }}</td>
            </tr>
            </tbody>
          </table>
        </div>
        <div class="stats-empty" *ngIf="!hasData">{{ emptyText }}</div>
      </div>
      <p class="stats-card-note" *ngIf="note">{{ note }}</p>
    </section>
  `
})
export class ChartCardComponent {
  @Input() title = '';
  @Input() subtitle = '';
  @Input() type: ChartType = 'line';
  @Input() data: ChartData | null = null;
  @Input() options: ChartOptions = {};
  @Input() height = 260;
  @Input() emptyText = 'Nothing to show for these filters.';
  @Input() note = '';
  /** Heading of the first column of the table view. */
  @Input() categoryLabel = 'Period';

  showTable = false;

  get labels(): string[] {
    return (this.data?.labels ?? []).map(label => String(label));
  }

  get hasData(): boolean {
    return !!this.data?.datasets?.some(dataset =>
      (dataset.data as unknown[]).some(value => typeof value === 'number' && value !== 0));
  }

  cell(value: unknown): string {
    return typeof value === 'number' ? formatCount(Math.round(value * 10) / 10) : '–';
  }
}
