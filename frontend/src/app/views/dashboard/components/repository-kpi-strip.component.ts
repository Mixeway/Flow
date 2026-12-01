import { Component, Input, OnChanges } from '@angular/core';
import { NgIf } from '@angular/common';
import { Router, RouterLink } from '@angular/router';
import { forkJoin } from 'rxjs';
import { Overview, StatsFilter } from '../../../model/stats-v2.models';
import { StatsV2Service } from '../../../service/StatsV2Service';
import { StatTileComponent } from '../../statistics/components/stat-tile.component';
import { isoDay } from '../../statistics/components/filter-bar.component';

/**
 * The four numbers the dashboard leads with, from the same statistics as the Statistics page so that they agree:
 * critical and high findings open now, findings past their SLA, findings found this week and the time to fix them.
 * Each one opens the statistics behind it.
 */
@Component({
  selector: 'app-repository-kpi-strip',
  standalone: true,
  imports: [NgIf, RouterLink, StatTileComponent],
  template: `
    <section class="insights-ui kpi-strip" aria-label="Security at a glance">
      <div class="stat-grid four">
        <app-stat-tile label="Critical and high open" [value]="criticalAndHigh" [previous]="null" hint="Default branches, now"
                       [drillable]="!!week" (open)="go({ severity: 'CRITICAL,HIGH' })"></app-stat-tile>
        <app-stat-tile label="Past SLA" [value]="week?.open?.slaBreached ?? null"
                       [hint]="week ? week.open.slaAtRisk + ' more at risk' : ''" [drillable]="!!week"
                       (open)="go({ tab: 'remediation' })"></app-stat-tile>
        <app-stat-tile label="New this week" [value]="week?.current?.introduced ?? null"
                       [previous]="week?.previous?.introduced ?? null" deltaLabel="vs the week before" goodWhen="down"
                       [drillable]="!!week" (open)="go({ range: 'custom', from: week!.from, to: week!.to })"></app-stat-tile>
        <app-stat-tile label="Mean time to fix" format="days" [value]="quarter?.current?.mttrDays ?? null"
                       [previous]="quarter?.previous?.mttrDays ?? null" deltaLabel="vs the 90 days before" goodWhen="down"
                       [drillable]="!!quarter" (open)="go({ tab: 'remediation' })"></app-stat-tile>
      </div>
      <a class="kpi-strip-link" routerLink="/stats">All statistics →</a>
    </section>
  `
})
export class RepositoryKpiStripComponent implements OnChanges {
  /** Changes when the repositories changed, so the numbers load again. */
  @Input() refresh = 0;

  week: Overview | null = null;
  quarter: Overview | null = null;

  constructor(private statsService: StatsV2Service, private router: Router) {}

  get criticalAndHigh(): number | null {
    const bySeverity = this.week?.open.bySeverity;
    return bySeverity ? (bySeverity['CRITICAL'] ?? 0) + (bySeverity['HIGH'] ?? 0) : null;
  }

  ngOnChanges(): void {
    forkJoin({ week: this.statsService.overview(lastDays(7)), quarter: this.statsService.overview(lastDays(90)) })
      .subscribe({
        next: ({ week, quarter }) => {
          this.week = week;
          this.quarter = quarter;
        },
        error: () => {
          this.week = null;
          this.quarter = null;
        }
      });
  }

  go(queryParams: Record<string, string>): void {
    this.router.navigate(['/stats'], { queryParams });
  }
}

function lastDays(days: number): StatsFilter {
  const to = new Date();
  const from = new Date();
  from.setDate(to.getDate() - (days - 1));
  return {
    from: isoDay(from), to: isoDay(to), teamIds: [], repoIds: [], branch: 'DEFAULT', sources: [], severities: [],
    exploitableOnly: false, assetType: 'CODE', subscriptionIds: [], criticalities: []
  };
}
