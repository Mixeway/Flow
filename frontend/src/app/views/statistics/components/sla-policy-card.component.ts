import { Component, EventEmitter, OnInit, Output } from '@angular/core';
import { NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { forkJoin } from 'rxjs';
import { Criticality, SEVERITIES, Severity, SlaPolicies, SlaRule } from '../../../model/stats-v2.models';
import { SlaPolicyService } from '../../../service/SlaPolicyService';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { humanize } from '../stats-format';

interface EditedRule {
  severity: Severity;
  enabled: boolean;
  days: number;
  atRiskDays: number;
}

/**
 * The SLA the findings are measured against, and where it is changed: an administrator sets the global SLA, a team
 * manager may give a team of theirs its own days for some severities. The server checks who may change what; the
 * role only decides which buttons are offered.
 */
@Component({
  selector: 'app-sla-policy-card',
  standalone: true,
  imports: [NgIf, NgFor, FormsModule],
  template: `
    <section class="stats-card">
      <header class="stats-card-header">
        <div>
          <h3>SLA policy</h3>
          <p class="stats-card-subtitle">Days to fix a finding by severity, and how many days before the due date it is at risk</p>
        </div>
        <div class="stats-card-actions" *ngIf="!editing && policies">
          <button type="button" class="view-toggle" *ngIf="isAdmin" (click)="editGlobal()">Edit global SLA</button>
          <button type="button" class="view-toggle" *ngIf="isAdmin" (click)="editCriticality('HIGH')">Set SLA by criticality</button>
          <button type="button" class="view-toggle" *ngIf="canEditTeams && teams.length" (click)="editTeam(teams[0].id)">Set a team's SLA</button>
        </div>
      </header>
      <div class="stats-error" *ngIf="error">{{ error }}</div>
      <p class="stats-card-note" *ngIf="saved">{{ saved }}</p>

      <ng-container *ngIf="policies && !editing">
        <div class="table-scroll">
          <table class="stats-table">
            <thead>
            <tr>
              <th>Scope</th>
              <th class="num" *ngFor="let severity of severities">{{ label(severity) }}</th>
            </tr>
            </thead>
            <tbody>
            <tr>
              <td class="strong">Global</td>
              <td class="num" *ngFor="let severity of severities">{{ describe(policies.global, severity) }}</td>
            </tr>
            <tr *ngFor="let entry of policies.byCriticality">
              <td>{{ criticalityLabel(entry.criticality) }}</td>
              <td class="num" *ngFor="let severity of severities">{{ describe(entry.rules, severity, true) }}</td>
            </tr>
            <tr *ngFor="let team of policies.teams">
              <td>{{ team.teamName }}</td>
              <td class="num" *ngFor="let severity of severities">{{ describe(team.rules, severity, true) }}</td>
            </tr>
            </tbody>
          </table>
        </div>
        <p class="stats-card-note">A dash means no SLA for that severity. Criticality and team rows show only what they set
          themselves; a team's own SLA comes first, then the one of the asset's criticality, then the global one.</p>
      </ng-container>

      <form *ngIf="editing" (ngSubmit)="save()" class="sla-editor">
        <div class="filter-field" *ngIf="editing === 'criticality'">
          <label class="filter-label" for="sla-criticality">Repositories and subscriptions of</label>
          <select id="sla-criticality" name="criticality" class="filter-input" [ngModel]="criticality" (ngModelChange)="editCriticality($event)">
            <option value="HIGH">High criticality</option>
            <option value="LOW">Low criticality</option>
          </select>
        </div>
        <div class="filter-field" *ngIf="editing === 'team'">
          <label class="filter-label" for="sla-team">Team</label>
          <select id="sla-team" name="team" class="filter-input" [ngModel]="teamId" (ngModelChange)="editTeam($event)">
            <option *ngFor="let team of teams" [ngValue]="team.id">{{ team.name }}</option>
          </select>
        </div>
        <table class="stats-table">
          <thead>
          <tr>
            <th>Severity</th>
            <th>{{ editing === 'global' ? 'Has an SLA' : 'Own SLA' }}</th>
            <th>Days to fix</th>
            <th>At risk days before</th>
          </tr>
          </thead>
          <tbody>
          <tr *ngFor="let rule of rules; let i = index">
            <td>{{ label(rule.severity) }}</td>
            <td><input type="checkbox" [name]="'enabled' + i" [(ngModel)]="rule.enabled" [attr.aria-label]="label(rule.severity) + ' has an SLA'"></td>
            <td><input type="number" min="1" class="filter-input small" [name]="'days' + i" [(ngModel)]="rule.days" [disabled]="!rule.enabled"
                       [attr.aria-label]="'Days to fix ' + label(rule.severity)"></td>
            <td><input type="number" min="0" class="filter-input small" [name]="'risk' + i" [(ngModel)]="rule.atRiskDays" [disabled]="!rule.enabled"
                       [attr.aria-label]="'At risk days of ' + label(rule.severity)"></td>
          </tr>
          </tbody>
        </table>
        <p class="stats-card-note" *ngIf="editing !== 'global'">Severities without their own SLA keep the global one.</p>
        <div class="sla-editor-actions">
          <button type="submit" class="view-toggle primary" [disabled]="saving">Save</button>
          <button type="button" class="view-toggle" (click)="cancel()" [disabled]="saving">Cancel</button>
        </div>
      </form>
    </section>
  `
})
export class SlaPolicyCardComponent implements OnInit {
  /** After a change of the SLA, so the statistics measured against it load again. */
  @Output() changed = new EventEmitter<void>();

  readonly severities: Severity[] = SEVERITIES;
  readonly isAdmin = localStorage.getItem('userRole') === 'ADMIN';
  readonly canEditTeams = this.isAdmin || localStorage.getItem('userRole') === 'TEAM_MANAGER';

  policies: SlaPolicies | null = null;
  teams: { id: number; name: string }[] = [];
  editing: 'global' | 'criticality' | 'team' | null = null;
  teamId: number | null = null;
  criticality: Criticality = 'HIGH';
  rules: EditedRule[] = [];
  saving = false;
  error = '';
  saved = '';

  constructor(private slaPolicyService: SlaPolicyService, private statsService: StatsV2Service) {}

  ngOnInit(): void {
    forkJoin({ policies: this.slaPolicyService.policies(), filters: this.statsService.filters() }).subscribe({
      next: ({ policies, filters }) => {
        this.policies = policies;
        this.teams = filters.teams;
      },
      error: () => this.error = 'The SLA policy could not be loaded.'
    });
  }

  describe(rules: SlaRule[], severity: Severity, ownOnly = false): string {
    const rule = rules.find(candidate => candidate.severity === severity);
    if (!rule) {
      return ownOnly ? '' : '–';
    }
    return `${rule.days} d (at risk ${rule.atRiskDays} d)`;
  }

  editGlobal(): void {
    this.editing = 'global';
    this.teamId = null;
    this.rules = this.edited(this.policies?.global ?? []);
    this.saved = '';
  }

  editCriticality(criticality: Criticality): void {
    this.editing = 'criticality';
    this.criticality = criticality;
    const own = this.policies?.byCriticality.find(entry => entry.criticality === criticality)?.rules ?? [];
    this.rules = this.edited(own, this.policies?.global ?? []);
    this.saved = '';
  }

  criticalityLabel(criticality: Criticality): string {
    return criticality === 'HIGH' ? 'High criticality' : criticality === 'LOW' ? 'Low criticality' : 'Normal';
  }

  editTeam(teamId: number): void {
    this.editing = 'team';
    this.teamId = teamId;
    const own = this.policies?.teams.find(team => team.teamId === teamId)?.rules ?? [];
    this.rules = this.edited(own, this.policies?.global ?? []);
    this.saved = '';
  }

  cancel(): void {
    this.editing = null;
    this.error = '';
  }

  save(): void {
    const rules: SlaRule[] = this.rules.filter(rule => rule.enabled)
      .map(rule => ({ severity: rule.severity, days: Number(rule.days), atRiskDays: Number(rule.atRiskDays) }));
    const invalid = rules.find(rule => !(rule.days >= 1) || !(rule.atRiskDays >= 0) || rule.atRiskDays >= rule.days);
    if (invalid) {
      this.error = `The SLA of ${this.label(invalid.severity)} needs at least one day, and fewer at-risk days than days.`;
      return;
    }
    const request = this.editing === 'team' && this.teamId !== null
      ? this.slaPolicyService.replaceForTeam(this.teamId, rules)
      : this.editing === 'criticality'
        ? this.slaPolicyService.replaceForCriticality(this.criticality, rules)
        : this.slaPolicyService.replaceGlobal(rules);
    this.saving = true;
    this.error = '';
    request.subscribe({
      next: () => {
        this.saving = false;
        this.saved = this.editing === 'team' ? 'The team SLA is saved.'
          : this.editing === 'criticality' ? `The SLA of ${this.criticalityLabel(this.criticality).toLowerCase()} is saved.` : 'The global SLA is saved.';
        this.editing = null;
        this.slaPolicyService.policies().subscribe(policies => this.policies = policies);
        this.changed.emit();
      },
      error: error => {
        this.saving = false;
        this.error = error?.status === 403 ? 'You may not change this SLA.' : 'The SLA could not be saved.';
      }
    });
  }

  label(severity: string): string {
    return humanize(severity);
  }

  /** One row per severity; a severity without a rule starts unticked, with the days of the fallback if any. */
  private edited(rules: SlaRule[], fallback: SlaRule[] = []): EditedRule[] {
    return this.severities.map(severity => {
      const rule = rules.find(candidate => candidate.severity === severity);
      const base = rule ?? fallback.find(candidate => candidate.severity === severity);
      return {
        severity,
        enabled: !!rule,
        days: base?.days ?? 30,
        atRiskDays: base?.atRiskDays ?? 5
      };
    });
  }
}
