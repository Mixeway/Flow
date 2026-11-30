import { Component, EventEmitter, Input, Output } from '@angular/core';
import { NgIf } from '@angular/common';
import { formatCount, formatDays, formatPercent } from '../stats-format';

/**
 * One headline number: label, value, and how it moved since the previous period. Whether a rise is good decides
 * the color of the change; an arrow and a sign say its direction, so the color never carries it alone.
 * When `drillable`, the tile opens the findings behind the number.
 */
@Component({
  selector: 'app-stat-tile',
  standalone: true,
  imports: [NgIf],
  template: `
    <button type="button" class="stat-tile" [class.drillable]="drillable" [disabled]="!drillable"
            (click)="open.emit()" [attr.aria-label]="ariaLabel">
      <span class="stat-label">{{ label }}</span>
      <span class="stat-value">{{ display }}<small *ngIf="unit && value !== null">{{ unit }}</small></span>
      <span class="stat-delta" *ngIf="deltaText" [class.good]="tone === 'good'" [class.bad]="tone === 'bad'">
        {{ deltaText }}<span class="stat-delta-period"> {{ deltaLabel }}</span>
      </span>
      <span class="stat-hint" *ngIf="!deltaText && hint">{{ hint }}</span>
    </button>
  `
})
export class StatTileComponent {
  @Input() label = '';
  @Input() value: number | null = null;
  @Input() format: 'count' | 'days' | 'percent' = 'count';
  /** The value of the previous period; no change is shown without it. */
  @Input() previous: number | null = null;
  @Input() deltaLabel = 'vs previous period';
  /** Whether a rise of the value is good news. */
  @Input() goodWhen: 'up' | 'down' | 'neither' = 'neither';
  @Input() hint = '';
  @Input() drillable = false;
  @Output() open = new EventEmitter<void>();

  get unit(): string {
    return this.format === 'days' ? ' d' : '';
  }

  get display(): string {
    return this.format === 'days' ? formatDays(this.value)
      : this.format === 'percent' ? formatPercent(this.value) : formatCount(this.value);
  }

  get change(): number | null {
    return this.value === null || this.previous === null ? null : this.value - this.previous;
  }

  get deltaText(): string {
    const change = this.change;
    if (change === null) {
      return '';
    }
    if (Math.abs(change) < 0.05) {
      return '→ no change';
    }
    const amount = this.format === 'days' ? `${formatDays(Math.abs(change))} d`
      : this.format === 'percent' ? `${Math.round(Math.abs(change))} pts` : formatCount(Math.abs(change));
    return change > 0 ? `▲ +${amount}` : `▼ −${amount}`;
  }

  get tone(): 'good' | 'bad' | 'neutral' {
    const change = this.change;
    if (change === null || Math.abs(change) < 0.05 || this.goodWhen === 'neither') {
      return 'neutral';
    }
    return (change > 0) === (this.goodWhen === 'up') ? 'good' : 'bad';
  }

  get ariaLabel(): string {
    const parts = [`${this.label}: ${this.display}${this.unit}`];
    if (this.deltaText) {
      parts.push(`${this.deltaText} ${this.deltaLabel}`);
    }
    if (this.drillable) {
      parts.push('show the findings');
    }
    return parts.join(', ');
  }
}
