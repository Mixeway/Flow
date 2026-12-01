import { Component, EventEmitter, Input, Output } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { CRITICALITIES, FilterOptions, SEVERITIES, StatsFilter } from '../../../model/stats-v2.models';
import { humanize } from '../stats-format';

export type RangePreset = '30d' | '90d' | '180d' | '365d' | 'custom';

/** What the filter bar changes: the filter, and which period preset it came from. */
export interface FilterChange {
  range: RangePreset;
  filter: StatsFilter;
}

/**
 * The one row of filters above every chart of the page. It offers only the teams and repositories the user may
 * see, as the server lists them; every change goes to the page, which keeps it in the address.
 */
@Component({
  selector: 'app-stats-filter-bar',
  standalone: true,
  imports: [NgFor, NgIf, FormsModule],
  template: `
    <div class="stats-filters" role="group" aria-label="Filters">
      <div class="filter-field">
        <span class="filter-label">Period</span>
        <div class="segmented-control">
          <button type="button" *ngFor="let preset of presets" [class.active]="range === preset.value"
                  [attr.aria-pressed]="range === preset.value" (click)="choosePreset(preset.value)">{{ preset.label }}</button>
          <button type="button" [class.active]="range === 'custom'" [attr.aria-pressed]="range === 'custom'"
                  (click)="range = 'custom'">Custom</button>
        </div>
      </div>
      <div class="filter-field" *ngIf="range === 'custom'">
        <label class="filter-label" for="stats-from">From</label>
        <input id="stats-from" type="date" class="filter-input" [max]="filter.to" [ngModel]="filter.from"
               (ngModelChange)="changeDates($event, filter.to)">
      </div>
      <div class="filter-field" *ngIf="range === 'custom'">
        <label class="filter-label" for="stats-to">To</label>
        <input id="stats-to" type="date" class="filter-input" [min]="filter.from" [max]="today" [ngModel]="filter.to"
               (ngModelChange)="changeDates(filter.from, $event)">
      </div>
      <div class="filter-field">
        <span class="filter-label">Findings of</span>
        <div class="segmented-control">
          <button type="button" [class.active]="filter.assetType === 'CODE'" [attr.aria-pressed]="filter.assetType === 'CODE'"
                  (click)="chooseAsset('CODE')">Repositories</button>
          <button type="button" [class.active]="filter.assetType === 'CLOUD'" [attr.aria-pressed]="filter.assetType === 'CLOUD'"
                  (click)="chooseAsset('CLOUD')">Cloud</button>
        </div>
      </div>
      <div class="filter-field">
        <label class="filter-label" for="stats-team">Team</label>
        <select id="stats-team" class="filter-input" [ngModel]="teamId" (ngModelChange)="chooseTeam($event)">
          <option [ngValue]="null">All teams</option>
          <option *ngFor="let team of options?.teams" [ngValue]="team.id">{{ team.name }}</option>
        </select>
      </div>
      <div class="filter-field">
        <label class="filter-label" for="stats-repo">{{ cloud ? 'Subscription' : 'Repository' }}</label>
        <select id="stats-repo" class="filter-input" [ngModel]="repoId" (ngModelChange)="chooseRepo($event)">
          <option [ngValue]="null">{{ cloud ? 'All subscriptions' : 'All repositories' }}</option>
          <option *ngFor="let repo of repositories" [ngValue]="repo.id">{{ repo.name }}</option>
        </select>
      </div>
      <div class="filter-field" *ngIf="!cloud">
        <label class="filter-label" for="stats-branch">Branches</label>
        <select id="stats-branch" class="filter-input" [ngModel]="filter.branch" (ngModelChange)="emit({ branch: $event })">
          <option value="DEFAULT">Default branch</option>
          <option value="ALL">All branches</option>
        </select>
      </div>
      <div class="filter-field">
        <span class="filter-label">Severity</span>
        <div class="chip-group">
          <button type="button" class="chip" *ngFor="let severity of severities" [class.active]="filter.severities.includes(severity)"
                  [attr.aria-pressed]="filter.severities.includes(severity)" (click)="toggle('severities', severity)">{{ label(severity) }}</button>
        </div>
      </div>
      <div class="filter-field">
        <span class="filter-label">Criticality</span>
        <div class="chip-group">
          <button type="button" class="chip" *ngFor="let criticality of criticalities" [class.active]="filter.criticalities.includes(criticality)"
                  [attr.aria-pressed]="filter.criticalities.includes(criticality)" (click)="toggle('criticalities', criticality)">{{ label(criticality) }}</button>
        </div>
      </div>
      <div class="filter-field">
        <label class="filter-label" for="stats-source">Source</label>
        <select id="stats-source" class="filter-input" [ngModel]="sourceValue" (ngModelChange)="emit({ sources: $event ? [$event] : [] })">
          <option [ngValue]="''">All sources</option>
          <option *ngFor="let source of options?.sources" [ngValue]="source">{{ label(source) }}</option>
        </select>
      </div>
      <label class="filter-check">
        <input type="checkbox" [ngModel]="filter.exploitableOnly" (ngModelChange)="emit({ exploitableOnly: $event })">
        Exploitable only
      </label>
      <button type="button" class="filter-reset" *ngIf="filtered" (click)="reset.emit()">Clear filters</button>
    </div>
  `
})
export class FilterBarComponent {
  @Input() filter!: StatsFilter;
  @Input() range: RangePreset = '90d';
  @Input() options: FilterOptions | null = null;
  @Output() changed = new EventEmitter<FilterChange>();
  @Output() reset = new EventEmitter<void>();

  readonly presets: { value: RangePreset; label: string }[] = [
    { value: '30d', label: '30d' },
    { value: '90d', label: '90d' },
    { value: '180d', label: '6m' },
    { value: '365d', label: '1y' }
  ];
  readonly severities = SEVERITIES;
  readonly criticalities = CRITICALITIES;
  readonly today = isoDay(new Date());

  get cloud(): boolean {
    return this.filter.assetType === 'CLOUD';
  }

  get teamId(): number | null {
    return this.filter.teamIds[0] ?? null;
  }

  /** The chosen repository, or subscription when the page counts cloud findings. */
  get repoId(): number | null {
    return (this.cloud ? this.filter.subscriptionIds[0] : this.filter.repoIds[0]) ?? null;
  }

  get sourceValue(): string {
    return this.filter.sources[0] ?? '';
  }

  get repositories() {
    const teamId = this.teamId;
    const assets = this.cloud ? this.options?.cloudSubscriptions : this.options?.repositories;
    return (assets ?? []).filter(repo => teamId === null || repo.teamId === teamId);
  }

  get filtered(): boolean {
    const f = this.filter;
    return this.range !== '90d' || f.teamIds.length > 0 || f.repoIds.length > 0 || f.branch !== 'DEFAULT'
      || f.sources.length > 0 || f.severities.length > 0 || f.exploitableOnly || f.assetType !== 'CODE'
      || f.criticalities.length > 0;
  }

  label(value: string): string {
    return humanize(value);
  }

  choosePreset(range: RangePreset): void {
    this.changed.emit({ range, filter: { ...this.filter, ...periodOf(range) } });
  }

  changeDates(from: string, to: string): void {
    if (from && to && from <= to) {
      this.changed.emit({ range: 'custom', filter: { ...this.filter, from, to } });
    }
  }

  chooseAsset(assetType: 'CODE' | 'CLOUD'): void {
    if (assetType !== this.filter.assetType) {
      this.emit({ assetType, repoIds: [], subscriptionIds: [], branch: 'DEFAULT' });
    }
  }

  chooseTeam(teamId: number | null): void {
    const assetStays = teamId === null || this.repositories.some(repo => repo.id === this.repoId && repo.teamId === teamId);
    this.emit({
      teamIds: teamId === null ? [] : [teamId],
      repoIds: assetStays ? this.filter.repoIds : [],
      subscriptionIds: assetStays ? this.filter.subscriptionIds : []
    });
  }

  chooseRepo(repoId: number | null): void {
    const chosen = repoId === null ? [] : [repoId];
    this.emit(this.cloud ? { subscriptionIds: chosen } : { repoIds: chosen });
  }

  toggle(key: 'severities' | 'criticalities', value: string): void {
    const values = this.filter[key] as string[];
    this.emit({ [key]: values.includes(value) ? values.filter(v => v !== value) : [...values, value] });
  }

  emit(change: Partial<StatsFilter>): void {
    this.changed.emit({ range: this.range, filter: { ...this.filter, ...change } });
  }
}

/** The days a period preset covers, up to today. */
export function periodOf(range: RangePreset): { from: string; to: string } {
  const days = range === '30d' ? 30 : range === '180d' ? 180 : range === '365d' ? 365 : 90;
  const to = new Date();
  const from = new Date();
  from.setDate(to.getDate() - (days - 1));
  return { from: isoDay(from), to: isoDay(to) };
}

export function isoDay(date: Date): string {
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${date.getFullYear()}-${month}-${day}`;
}
