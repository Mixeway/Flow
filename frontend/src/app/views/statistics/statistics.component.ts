import { Component, DestroyRef, OnInit, ViewEncapsulation } from '@angular/core';
import { NgIf } from '@angular/common';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  TabDirective,
  TabPanelComponent,
  TabsComponent,
  TabsContentComponent,
  TabsListComponent
} from '@coreui/angular';
import { CRITICALITIES, Criticality, DrillDown, FilterOptions, StatsFilter } from '../../model/stats-v2.models';
import { StatsV2Service } from '../../service/StatsV2Service';
import { currentTheme, onThemeChange, StatsTheme } from './stats-theme';
import { FilterBarComponent, FilterChange, periodOf, RangePreset } from './components/filter-bar.component';
import { FindingsDrilldownComponent } from './components/findings-drilldown.component';
import { OverviewTabComponent } from './tabs/overview-tab.component';
import { RemediationTabComponent } from './tabs/remediation-tab.component';
import { RANKINGS_OF_FINDINGS, RANKINGS_OF_TEAMS, RankingsTabComponent } from './tabs/rankings-tab.component';
import { CoverageTabComponent } from './tabs/coverage-tab.component';
import { AiTriageTabComponent } from './tabs/ai-triage-tab.component';

type Tab = 'overview' | 'remediation' | 'teams' | 'vulnerabilities' | 'coverage' | 'ai';

const TABS: Tab[] = ['overview', 'remediation', 'teams', 'vulnerabilities', 'coverage', 'ai'];
const RANGES: RangePreset[] = ['30d', '90d', '180d', '365d', 'custom'];
const DAY = /^\d{4}-\d{2}-\d{2}$/;

/**
 * The statistics page. Its whole state lives in the address (tab, period, team, repository, branches, severities,
 * source), so a view can be bookmarked or shared and the back button undoes a filter. The server limits every
 * number to what the user may see; the page only offers the teams and repositories it lists.
 */
@Component({
  selector: 'app-statistics',
  standalone: true,
  imports: [NgIf, RouterLink, TabsComponent, TabsListComponent, TabDirective, TabsContentComponent, TabPanelComponent,
    FilterBarComponent, FindingsDrilldownComponent, OverviewTabComponent, RemediationTabComponent, RankingsTabComponent,
    CoverageTabComponent, AiTriageTabComponent],
  templateUrl: './statistics.component.html',
  styleUrls: ['./statistics.component.scss'],
  encapsulation: ViewEncapsulation.None
})
export class StatisticsComponent implements OnInit {
  filter: StatsFilter | null = null;
  range: RangePreset = '90d';
  tab: Tab = 'overview';
  options: FilterOptions | null = null;
  theme: StatsTheme = currentTheme();
  drillDown: DrillDown | null = null;
  readonly teamRankings = RANKINGS_OF_TEAMS;
  readonly findingRankings = RANKINGS_OF_FINDINGS;

  constructor(private route: ActivatedRoute, private router: Router, private statsService: StatsV2Service,
              private destroyRef: DestroyRef) {}

  ngOnInit(): void {
    this.statsService.filters().pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: options => this.options = options,
      error: () => this.options = { teams: [], repositories: [], cloudSubscriptions: [], sources: [], severities: [] }
    });
    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(params => this.read(params));
    const stop = onThemeChange(() => this.theme = currentTheme());
    this.destroyRef.onDestroy(stop);
  }

  private read(params: ParamMap): void {
    const tab = params.get('tab') as Tab;
    this.tab = TABS.includes(tab) ? tab : 'overview';
    const range = params.get('range') as RangePreset;
    this.range = RANGES.includes(range) ? range : '90d';

    let period = periodOf(this.range);
    const from = params.get('from') ?? '';
    const to = params.get('to') ?? '';
    if (this.range === 'custom' && DAY.test(from) && DAY.test(to) && from <= to) {
      period = { from, to };
    } else if (this.range === 'custom') {
      this.range = '90d';
      period = periodOf('90d');
    }
    const filter: StatsFilter = {
      ...period,
      teamIds: ids(params.get('teams')),
      repoIds: ids(params.get('repos')),
      branch: params.get('branch') === 'ALL' ? 'ALL' : 'DEFAULT',
      severities: list(params.get('severity')),
      sources: list(params.get('source')),
      exploitableOnly: params.get('exploitable') === 'true',
      assetType: params.get('asset') === 'cloud' ? 'CLOUD' : 'CODE',
      subscriptionIds: ids(params.get('subscriptions')),
      criticalities: list(params.get('criticality')).filter(value => CRITICALITIES.includes(value as Criticality)) as Criticality[]
    };
    if (filter.assetType === 'CLOUD') {
      filter.repoIds = [];
      filter.branch = 'DEFAULT';
    } else {
      filter.subscriptionIds = [];
    }
    // A new filter object makes every tab load again; switching tabs alone must not.
    if (JSON.stringify(filter) !== JSON.stringify(this.filter)) {
      this.filter = filter;
    }
  }

  changeFilter(change: FilterChange): void {
    const filter = change.filter;
    this.navigate({
      range: change.range === '90d' ? null : change.range,
      from: change.range === 'custom' ? filter.from : null,
      to: change.range === 'custom' ? filter.to : null,
      teams: filter.teamIds.length ? filter.teamIds.join(',') : null,
      repos: filter.repoIds.length ? filter.repoIds.join(',') : null,
      branch: filter.branch === 'ALL' ? 'ALL' : null,
      severity: filter.severities.length ? filter.severities.join(',') : null,
      source: filter.sources.length ? filter.sources.join(',') : null,
      exploitable: filter.exploitableOnly ? 'true' : null,
      asset: filter.assetType === 'CLOUD' ? 'cloud' : null,
      subscriptions: filter.subscriptionIds.length ? filter.subscriptionIds.join(',') : null,
      criticality: filter.criticalities.length ? filter.criticalities.join(',') : null
    });
  }

  /** Focuses the page on a team or repository a ranking was clicked at. */
  narrow(change: Partial<StatsFilter>): void {
    if (this.filter) {
      this.changeFilter({ range: this.range, filter: { ...this.filter, ...change } });
    }
  }

  resetFilters(): void {
    this.router.navigate([], { relativeTo: this.route, queryParams: { tab: this.tab === 'overview' ? null : this.tab } });
  }

  changeTab(key: string | number | undefined): void {
    const tab = String(key) as Tab;
    if (TABS.includes(tab) && tab !== this.tab) {
      this.navigate({ tab: tab === 'overview' ? null : tab });
    }
  }

  private navigate(queryParams: Record<string, string | null>): void {
    this.router.navigate([], { relativeTo: this.route, queryParams, queryParamsHandling: 'merge' });
  }
}

function ids(value: string | null): number[] {
  return list(value).map(Number).filter(id => Number.isInteger(id) && id > 0);
}

function list(value: string | null): string[] {
  return value ? value.split(',').map(part => part.trim()).filter(Boolean) : [];
}
