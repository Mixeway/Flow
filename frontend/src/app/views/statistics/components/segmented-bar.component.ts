import { Component, Input } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { formatCount } from '../stats-format';

export interface BarPart {
  label: string;
  value: number;
  color: string;
}

/**
 * One whole split into parts, widths proportional to the values. Thin: 8px, no text, for table rows that list
 * the numbers beside it. Tall: 28px with each part's count inside when it fits, and a legend of the names.
 * Hovering a part, and the bar's accessible name, give every part's name and count.
 */
@Component({
  selector: 'app-segmented-bar',
  standalone: true,
  imports: [NgFor, NgIf],
  template: `
    <div class="segmented-bar" *ngIf="!legendOnly" [class.tall]="tall" role="img" [attr.aria-label]="ariaLabel">
      <ng-container *ngFor="let part of visibleParts">
        <span class="segment" [style.flex-grow]="part.value" [style.background]="part.color"
              [title]="part.label + ': ' + count(part.value)">
          <span class="segment-label" *ngIf="tall && share(part) >= 0.08" [style.color]="ink(part.color)">{{ count(part.value) }}</span>
        </span>
      </ng-container>
      <span class="segment empty" *ngIf="!visibleParts.length"></span>
    </div>
    <div class="segmented-legend" *ngIf="legend">
      <span class="legend-item" *ngFor="let part of parts">
        <span class="legend-swatch" [style.background]="part.color"></span>{{ part.label }}
        <span class="legend-value" *ngIf="!legendOnly && (!tall || share(part) < 0.08)">{{ count(part.value) }}</span>
      </span>
    </div>
  `
})
export class SegmentedBarComponent {
  @Input() parts: BarPart[] = [];
  @Input() tall = false;
  @Input() legend = false;
  /** Only the legend, naming the parts of the bars in the rows below. */
  @Input() legendOnly = false;
  @Input() name = '';

  get total(): number {
    return this.parts.reduce((sum, part) => sum + part.value, 0);
  }

  get visibleParts(): BarPart[] {
    return this.parts.filter(part => part.value > 0);
  }

  share(part: BarPart): number {
    return this.total ? part.value / this.total : 0;
  }

  count(value: number): string {
    return formatCount(value);
  }

  get ariaLabel(): string {
    return `${this.name}${this.name ? ': ' : ''}${this.parts.map(part => `${part.label} ${part.value}`).join(', ')}`;
  }

  /** White or near-black text, whichever reads on the fill. */
  ink(color: string): string {
    const hex = color.replace('#', '');
    const [r, g, b] = [0, 2, 4].map(offset => parseInt(hex.substring(offset, offset + 2), 16) / 255);
    return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.5 ? '#0b0b0b' : '#ffffff';
  }
}
