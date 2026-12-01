import { Component, OnInit } from '@angular/core';
import { Router } from '@angular/router';
import { AuthService } from '../../service/AuthService';
import { ComponentsService } from '../../service/ComponentsService';
import { InventoryEntry, RiskInventoryComponent } from '../shared/risk-inventory/risk-inventory.component';

/**
 * The open-source components of the repositories the user can access: the ones with open vulnerabilities first,
 * riskiest on top, then the rest of the inventory. A component opens its findings, which one upgrade fixes together.
 */
@Component({
  selector: 'app-components',
  standalone: true,
  imports: [RiskInventoryComponent],
  template: `
    <div class="stats-page inventory-page">
      <header class="stats-header">
        <div>
          <h1>Components</h1>
          <p class="stats-subtitle">Open-source libraries found by the SCA scans of the repositories you can access.
            Click a component to see its open findings.</p>
        </div>
      </header>
      <section class="stats-card">
        <app-risk-inventory dimension="COMPONENT" [sources]="['SCA']" nameLabel="Component" plural="components"
                            [entries]="entries" searchPlaceholder="Search package or version, e.g. log4j"></app-risk-inventory>
      </section>
    </div>
  `
})
export class ComponentsComponent implements OnInit {
  /** Every component in scope, so the ones without vulnerabilities are listed too; null until loaded. */
  entries: InventoryEntry[] | null = null;

  constructor(private router: Router, private authService: AuthService, private componentsService: ComponentsService) {}

  ngOnInit(): void {
    this.authService.hc().subscribe({ error: () => this.router.navigate(['/login']) });
    this.componentsService.getComponents().subscribe({
      next: (rows: any[]) => {
        const seen = new Set<string>();
        this.entries = (rows ?? []).map(row => row?.component ?? row).filter(component => component?.id != null)
          .map(component => ({
            key: String(component.id),
            // The statistics label a component the same way, so the two lists merge on it.
            label: `${component.groupId ?? component.groupid ? (component.groupId ?? component.groupid) + ':' : ''}${component.name}@${component.version}`
          }))
          .filter(entry => !seen.has(entry.key) && !!seen.add(entry.key))
          .sort((a, b) => a.label.localeCompare(b.label));
      },
      error: () => this.entries = null
    });
  }
}
