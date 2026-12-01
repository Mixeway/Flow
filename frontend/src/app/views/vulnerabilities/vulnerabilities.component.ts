import { Component, OnInit, ViewChild } from '@angular/core';
import { NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { Router } from '@angular/router';
import {
  ButtonCloseDirective,
  ModalBodyComponent,
  ModalComponent,
  ModalFooterComponent,
  ModalHeaderComponent,
  ModalTitleDirective,
  ToastBodyComponent,
  ToastComponent,
  ToasterComponent,
  ToastHeaderComponent
} from '@coreui/angular';
import { MarkdownModule, provideMarkdown } from 'ngx-markdown';
import { AuthService } from '../../service/AuthService';
import { VulnerabilityService } from '../../service/VulnerabilityService';
import { BreakdownRow } from '../../model/stats-v2.models';
import { RiskInventoryComponent } from '../shared/risk-inventory/risk-inventory.component';
import { formatCount } from '../statistics/stats-format';

interface VulnerabilityText {
  id: number;
  description: string | null;
  recommendation: string | null;
  ref: string | null;
}

/**
 * Every vulnerability with open findings in what the user may see, the riskiest first, ranked like the statistics.
 * A name opens what the vulnerability is and how to fix it, with its findings one click away; administrators edit
 * the description, recommendation and references there.
 */
@Component({
  selector: 'app-vulnerabilities',
  standalone: true,
  imports: [NgIf, FormsModule, MarkdownModule, RiskInventoryComponent, ModalComponent, ModalHeaderComponent,
    ModalTitleDirective, ModalBodyComponent, ModalFooterComponent, ButtonCloseDirective, ToasterComponent,
    ToastComponent, ToastHeaderComponent, ToastBodyComponent],
  providers: [provideMarkdown()],
  template: `
    <div class="stats-page inventory-page">
      <header class="stats-header">
        <div>
          <h1>Vulnerabilities</h1>
          <p class="stats-subtitle">Vulnerabilities with open findings in the repositories you can access, the riskiest first.
            Click a name for what it is and how to fix it.</p>
        </div>
      </header>
      <section class="stats-card">
        <app-risk-inventory #inventory dimension="VULNERABILITY" nameLabel="Vulnerability" plural="vulnerabilities"
                            [sourceFilter]="true" searchPlaceholder="Search vulnerabilities, e.g. CVE-2021-44228"
                            (picked)="open($event)"></app-risk-inventory>
      </section>
    </div>

    <c-modal size="lg" alignment="center" scrollable [visible]="!!selected" (visibleChange)="!$event && close()">
      <c-modal-header>
        <h5 cModalTitle>{{ selected?.label }}</h5>
        <button cButtonClose (click)="close()" aria-label="Close"></button>
      </c-modal-header>
      <c-modal-body class="insights-ui vulnerability-details" *ngIf="selected as row">
        <p class="vulnerability-counts">
          <strong>{{ count(row.open) }}</strong> open
          <span *ngIf="row.critical"> · {{ row.critical }} critical</span><span *ngIf="row.high"> · {{ row.high }} high</span>
          · in {{ row.affectedRepositories }} {{ row.affectedRepositories === 1 ? 'repository' : 'repositories' }}
          <span *ngIf="row.exploitable" class="exploit"> · ⚑ {{ row.exploitable }} exploitable</span>
          <span *ngIf="row.breached" class="breached"> · {{ row.breached }} past SLA</span>
        </p>

        <ng-container *ngIf="!editing; else editForm">
          <div class="stats-loading" *ngIf="loadingText">Loading the description…</div>
          <ng-container *ngIf="!loadingText">
            <section *ngIf="text?.description">
              <h6 class="section-title">What it is</h6>
              <markdown [data]="text!.description!"></markdown>
            </section>
            <section *ngIf="text?.recommendation">
              <h6 class="section-title">How to fix</h6>
              <markdown [data]="text!.recommendation!"></markdown>
            </section>
            <section *ngIf="text?.ref">
              <h6 class="section-title">References</h6>
              <markdown [data]="text!.ref!"></markdown>
            </section>
            <p class="muted" *ngIf="!text?.description && !text?.recommendation && !text?.ref">
              The scanners gave no description for this vulnerability.<ng-container *ngIf="isAdmin"> You can add one.</ng-container>
            </p>
          </ng-container>
        </ng-container>

        <ng-template #editForm>
          <label class="filter-label" for="vulnDescription">What it is</label>
          <textarea id="vulnDescription" class="form-control mb-3" rows="5" [(ngModel)]="draft.description"></textarea>
          <label class="filter-label" for="vulnRecommendation">How to fix</label>
          <textarea id="vulnRecommendation" class="form-control mb-3" rows="4" [(ngModel)]="draft.recommendation"></textarea>
          <label class="filter-label" for="vulnRef">References</label>
          <textarea id="vulnRef" class="form-control" rows="3" [(ngModel)]="draft.ref"></textarea>
          <p class="muted small mt-2">Markdown is supported. The text is shown with every finding of this vulnerability.</p>
        </ng-template>
      </c-modal-body>
      <c-modal-footer>
        <ng-container *ngIf="!editing">
          <button type="button" class="btn btn-outline-secondary btn-sm" *ngIf="isAdmin && text" (click)="startEditing()">Edit text</button>
          <button type="button" class="btn btn-primary btn-sm" (click)="showFindings()">Show open findings</button>
        </ng-container>
        <ng-container *ngIf="editing">
          <button type="button" class="btn btn-outline-secondary btn-sm" (click)="editing = false">Cancel</button>
          <button type="button" class="btn btn-primary btn-sm" [disabled]="saving" (click)="save()">Save</button>
        </ng-container>
      </c-modal-footer>
    </c-modal>

    <c-toaster placement="top-end" class="p-3" position="fixed">
      <c-toast [color]="toastColor" [visible]="!!toast" (visibleChange)="!$event && (toast = '')">
        <c-toast-header>Vulnerabilities</c-toast-header>
        <c-toast-body><p>{{ toast }}</p></c-toast-body>
      </c-toast>
    </c-toaster>
  `
})
export class VulnerabilitiesComponent implements OnInit {
  @ViewChild('inventory') inventory?: RiskInventoryComponent;

  readonly isAdmin = localStorage.getItem('userRole') === 'ADMIN';
  selected: BreakdownRow | null = null;
  text: VulnerabilityText | null = null;
  loadingText = false;
  editing = false;
  saving = false;
  draft = { description: '', recommendation: '', ref: '' };
  toast = '';
  toastColor: 'success' | 'danger' = 'success';

  /** Texts of the vulnerabilities, loaded the first time one is opened. */
  private texts: Map<number, VulnerabilityText> | null = null;

  constructor(private authService: AuthService, private router: Router, private vulnerabilityService: VulnerabilityService) {}

  ngOnInit(): void {
    this.authService.hc().subscribe({ error: () => this.router.navigate(['/login']) });
  }

  open(row: BreakdownRow): void {
    this.selected = row;
    this.editing = false;
    if (this.texts) {
      this.text = this.texts.get(Number(row.key)) ?? emptyText(row);
      return;
    }
    this.text = null;
    this.loadingText = true;
    this.vulnerabilityService.getVulnerabilities().subscribe({
      next: (rows: any[]) => {
        this.texts = new Map((rows ?? []).filter(item => item?.vulnerability)
          .map(item => [Number(item.vulnerability.id), {
            id: Number(item.vulnerability.id), description: item.vulnerability.description ?? null,
            recommendation: item.vulnerability.recommendation ?? null, ref: item.vulnerability.ref ?? null
          }]));
        this.loadingText = false;
        if (this.selected) {
          this.text = this.texts.get(Number(this.selected.key)) ?? emptyText(this.selected);
        }
      },
      error: () => {
        this.loadingText = false;
        this.text = emptyText(row);
      }
    });
  }

  close(): void {
    this.selected = null;
    this.editing = false;
  }

  showFindings(): void {
    const row = this.selected;
    this.close();
    if (row) {
      this.inventory?.openFindings(row, 'OPEN');
    }
  }

  startEditing(): void {
    this.draft = {
      description: this.text?.description ?? '', recommendation: this.text?.recommendation ?? '', ref: this.text?.ref ?? ''
    };
    this.editing = true;
  }

  save(): void {
    if (!this.selected) {
      return;
    }
    const id = Number(this.selected.key);
    this.saving = true;
    this.vulnerabilityService.patchVuln({ id, ...this.draft }).subscribe({
      next: () => {
        this.saving = false;
        this.editing = false;
        this.text = { id, description: this.draft.description || null, recommendation: this.draft.recommendation || null, ref: this.draft.ref || null };
        this.texts?.set(id, this.text);
        this.notify('success', 'The vulnerability text was saved.');
      },
      error: () => {
        this.saving = false;
        this.notify('danger', 'The vulnerability text could not be saved.');
      }
    });
  }

  count(value: number): string {
    return formatCount(value);
  }

  private notify(color: 'success' | 'danger', message: string): void {
    this.toastColor = color;
    this.toast = message;
  }
}

function emptyText(row: BreakdownRow): VulnerabilityText {
  return { id: Number(row.key), description: null, recommendation: null, ref: null };
}
