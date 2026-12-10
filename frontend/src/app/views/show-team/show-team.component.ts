import { AssetStats, AssetStatsService } from '../../service/AssetStatsService';
import { RepositoryListService } from '../../service/RepositoryListService';
import { FindingDetails, FindingGroup } from '../../model/repository-findings.models';
import { RepositoryFindingsComponent } from '../show-repo/repository-findings/repository-findings.component';
import { RepositoryOverviewComponent } from '../show-repo/repository-overview/repository-overview.component';
import { VulnerabilityDetailsComponent } from '../show-repo/vulnerability-details/vulnerability-details.component';
import { AssetGlanceComponent } from '../shared/asset-glance/asset-glance.component';
import { RepositoryFocus } from '../show-repo/repository-info/repository-info.component';
import {
    AfterViewInit,
    ChangeDetectorRef,
    Component,
    OnInit, ViewEncapsulation,
} from '@angular/core';
import {
    MarkdownModule,
    provideMarkdown,
} from 'ngx-markdown';
import {
    AlertComponent,
    BadgeComponent,
    ButtonDirective,
    CardBodyComponent,
    CardComponent,
    CardFooterComponent,
    CardHeaderComponent,
    ColComponent,
    FormCheckComponent,
    FormCheckInputDirective,
    FormCheckLabelDirective,
    FormLabelDirective,
    FormSelectDirective,
    InputGroupComponent,
    InputGroupTextDirective,
    ProgressComponent,
    RowComponent,
    SpinnerComponent,
    TabDirective,
    TabPanelComponent,
    TabsComponent,
    TabsContentComponent,
    TabsListComponent,
    TemplateIdDirective,
    WidgetStatCComponent,
    ModalModule,
    WidgetStatFComponent,
    ToastBodyComponent,
    ToastComponent,
    ToastHeaderComponent,
    ToasterComponent,
    AccordionItemComponent,
    AccordionButtonDirective,
    AccordionComponent,
    ListGroupDirective,
    ListGroupItemDirective,
    TooltipDirective, ContainerComponent,
} from '@coreui/angular';
import {IconComponent, IconDirective, IconSetService} from '@coreui/icons-angular';
import {
    brandSet,
    cilArrowRight,
    cilBug,
    cilCenterFocus,
    cilChartPie,
    cilCommentSquare,
    cilBurn,
    cilGraph,
    cilTrash,
    cilVolumeOff,
    cilMagnifyingGlass, freeSet,
} from '@coreui/icons';
import {ChartjsComponent} from '@coreui/angular-chartjs';
import {ChartData} from 'chart.js/dist/types';
import {ChartOptions} from 'chart.js';
import {NgxDatatableModule} from '@swimlane/ngx-datatable';
import {DatePipe, NgForOf, NgIf} from '@angular/common';
import {RepoService} from '../../service/RepoService';
import {CloudSubscriptionService} from '../../service/CloudSubscriptionService';
import {AuthService} from '../../service/AuthService';
import {ActivatedRoute, Router, RouterLink} from '@angular/router';
import {FindingDTO, SingleFindingDTO} from '../../model/FindingDTO';
import {FormsModule} from '@angular/forms';
import {TeamService} from "../../service/TeamService";
import {TeamFindingsService} from "../../service/TeamFindingsService";
import {JiraService} from "../../service/JiraService";
import {TeamFindingSourceStatDTO} from "../../model/TeamFindingSourceStatDTO";
import {TeamVulnerabilityDetailsComponent} from "./team-vulnerability-details/team-vulnerability-details.component";
import {TeamInfoComponent} from "./team-info/team-info.component";
import {TeamVulnerabilitySummaryComponent} from "./team-vulnerability-summary/team-vulnerability-summary.component";
import {ScanHistoryComponent} from "../shared/scan-history/scan-history.component";
import {TeamStatisticsChartComponent} from "./team-statistics-chart/team-statistics-chart.component";
import {TeamVulnerabilitiesTableComponent} from "./team-vulnerabilities-table/team-vulnerabilities-table.component";
import {forkJoin, Subscription} from "rxjs";

interface Vulnerability {
    id: number;
    name: string;
    source: string;
    location: string;
    severity: string;
    inserted: string;
    last_seen: string;
    status: string;
    urgency?: string;
    component_name: string;
    repoUrl: string;
}


interface Location {
    [key: string]: string;
}

interface AppDataType {
    id: number;
    categoryName: string;
    name: string;
    categoryGroups: string[];
    location: Location;
}

interface GroupedAppDataType {
    categoryGroup: string;
    appDataTypes: AppDataType[];
}

export interface TeamFindingStats {
    id: number;
    date: string; // Using string to represent ISO date format
    sastCritical?: number;
    sastHigh?: number;
    sastMedium?: number;
    sastRest?: number;
    dastCritical?: number;
    dastHigh?: number;
    dastMedium?: number;
    dastRest?: number;
    scaCritical?: number;
    scaHigh?: number;
    scaMedium?: number;
    scaRest?: number;
    iacCritical?: number;
    iacHigh?: number;
    iacMedium?: number;
    iacRest?: number;
    secretsCritical?: number;
    secretsHigh?: number;
    secretsMedium?: number;
    secretsRest?: number;
    gitlabCritical?: number;
    gitlabHigh?: number;
    gitlabMedium?: number;
    gitlabRest?: number;
    criticalFindings?: number;// Cloud findings
    highFindings?: number; // Cloud findings
    openedFindings: number;
    removedFindings: number;
    reviewedFindings?: number;
    averageFixTime: number;
}

interface Team {
    id: number;
    name: string;
    remoteIdentifier: string | null;
    users: TeamUser[];
}

interface TeamUser {
    id: number;
    username: string;
}


@Component({
    selector: 'app-show-team',
    standalone: true,
    imports: [
        RowComponent,
        ColComponent,
        CardComponent,
        ButtonDirective,
        IconDirective,
        CardFooterComponent,
        ProgressComponent,
        CardBodyComponent,
        ChartjsComponent,
        CardHeaderComponent,
        WidgetStatCComponent,
        TemplateIdDirective,
        TabsListComponent,
        TabsContentComponent,
        TabPanelComponent,
        TabsComponent,
        TabDirective,
        NgxDatatableModule,
        BadgeComponent,
        NgIf,
        AlertComponent,
        SpinnerComponent,
        InputGroupComponent,
        InputGroupTextDirective,
        FormCheckComponent,
        FormLabelDirective,
        FormSelectDirective,
        FormCheckLabelDirective,
        FormCheckInputDirective,
        ModalModule,
        DatePipe,
        NgForOf,
        WidgetStatFComponent,
        IconComponent,
        FormsModule,
        ToastBodyComponent,
        ToastComponent,
        ToastHeaderComponent,
        ToasterComponent,
        AccordionItemComponent,
        AccordionButtonDirective,
        AccordionComponent,
        ListGroupDirective,
        ListGroupItemDirective,
        TooltipDirective,
        MarkdownModule,
        ContainerComponent,
        TeamVulnerabilityDetailsComponent,
        TeamInfoComponent,
        TeamVulnerabilitySummaryComponent,
        ScanHistoryComponent,
        TeamStatisticsChartComponent,
        TeamVulnerabilitiesTableComponent,
        RouterLink,
        RepositoryFindingsComponent,
        RepositoryOverviewComponent,
        VulnerabilityDetailsComponent,
        AssetGlanceComponent,
    ],
    templateUrl: './show-team.component.html',
    styleUrls: ['./show-team.component.scss'],
    providers: [DatePipe, provideMarkdown()],
    encapsulation: ViewEncapsulation.None
})
export class ShowTeamComponent implements OnInit, AfterViewInit {
    teamData: any;
    teamId: string = '';
    reposData: any[] = [];
    cloudSubscriptionsData: any;
    findings: FindingDTO | undefined;
    icons = {
        cilChartPie,
        cilArrowRight,
        cilBug,
        cilCenterFocus,
        cilCommentSquare,
        cilBurn,
        cilGraph,
        cilTrash,
        cilVolumeOff,
        cilMagnifyingGlass,
    };
    sourceStats: TeamFindingSourceStatDTO = new TeamFindingSourceStatDTO();
    chartPieData: ChartData | undefined;
    singleVuln: SingleFindingDTO | undefined;
    suppressReason: string = '';
    suppressReasons: string[] = ['WONT_FIX', 'FALSE_POSITIVE', 'ACCEPTED'];
    counts: any;
    grouppedDataTypes: any;
    isAccordionVisible: boolean[] = [];
    /** Backlog of the last 30 days and headline numbers of the team's code, from the statistics API. */
    assetStats: AssetStats | null = null;
    filtersNew: { [key: string]: string } = {
        group: '',
        name: '',
        version: '',
    };
    scanRunning: boolean = false;
    userRole: string = 'USER';

    filteredComponents: any[] = [];
    scanInfos: any[] = [];
    scanInfosFiltered: any[] = [];
    cloudScanInfos: any[] = [];
    allScanInfos: any[] = [];

    options = {
        maintainAspectRatio: false,
    };
    months = [
        'January',
        'February',
        'March',
        'April',
        'May',
        'June',
        'July',
        'August',
        'September',
        'October',
        'November',
        'December',
    ];

    public options2: ChartOptions<'line'> = {
        responsive: true,
        scales: {
            x: {
                stacked: true,
            },
            y: {
                stacked: false,
            },
        },
    };

    chartLineData: ChartData = {
        labels: [],
        datasets: [
            {
                label: 'SAST',
                backgroundColor: 'rgba(220, 220, 220, 0.2)',
                borderColor: 'rgba(220, 220, 220, 1)',
                pointBackgroundColor: 'rgba(220, 220, 220, 1)',
                pointBorderColor: '#fff',
                data: [],
            },
            {
                label: 'IaC',
                backgroundColor: 'rgba(151, 187, 205, 0.2)',
                borderColor: 'rgb(71, 180, 234)',
                pointBackgroundColor: 'rgb(71, 163, 211)',
                pointBorderColor: '#bd7777',
                data: [],
            },
            {
                label: 'Secrets',
                backgroundColor: 'rgba(151, 187, 205, 0.2)',
                borderColor: 'rgb(28, 197, 45)',
                pointBackgroundColor: 'rgb(102, 190, 107)',
                pointBorderColor: '#bd7777',
                data: [],
            },
            {
                label: 'SCA',
                backgroundColor: 'rgba(151, 187, 205, 0.2)',
                borderColor: 'rgb(210, 124, 56)',
                pointBackgroundColor: 'rgb(128, 101, 56)',
                pointBorderColor: '#bd7777',
                data: [],
            },
            {
                label: 'GitLab',
                backgroundColor: 'rgba(151, 187, 205, 0.2)',
                borderColor: 'rgba(255,127,52,0.68)',
                pointBackgroundColor: 'rgba(255,118,151,0.68)',
                pointBorderColor: '#bd7777',
                data: [],
            },
            {
                label: 'DAST',
                backgroundColor: 'rgba(255, 159, 64, 0.2)', // Example color, adjust as needed
                borderColor: 'rgb(255, 159, 64)',
                pointBackgroundColor: 'rgb(255, 159, 64)',
                pointBorderColor: '#fff',
                data: [],
            },
        ],
    };

    vulns: Vulnerability[] = [];
    filteredVulns = [...this.vulns]; // a copy of the original rows for filtering

    filters: { [key: string]: string } = {
        actions: '',
        name: '',
        location: '',
        component_name: '',
        source: '',
        status: '',
        severity: '',
        dates: '',
    };

    private storageKey(): string {
        return `teamFilters:${this.teamId || 'unknown'}`;
    }

    showRemoved: boolean = false;
    showSuppressed: boolean = false;
    showUrgent: boolean = false;
    showNotable: boolean = false;
    hasUrgentFindings: boolean = false;
    hasNotableFindings: boolean = false;
    statusFilter: string = '';

    private saveFilterState(): void {
        try {
            const state = {
                filters: this.filters,
                showRemoved: this.showRemoved,
                showSuppressed: this.showSuppressed,
                showUrgent: this.showUrgent,
                showNotable: this.showNotable,
                statusFilter: this.statusFilter,
                vulnerabilitiesLimit: this.vulnerabilitiesLimit
            };
            localStorage.setItem(this.storageKey(), JSON.stringify(state));
        } catch (_) {}
    }

    private restoreFilterState(): void {
        try {
            const raw = localStorage.getItem(this.storageKey());
            if (!raw) return;
            const state = JSON.parse(raw);
            if (state?.filters) this.filters = { ...this.filters, ...state.filters };
            if (typeof state?.showRemoved === 'boolean') this.showRemoved = state.showRemoved;
            if (typeof state?.showSuppressed === 'boolean') this.showSuppressed = state.showSuppressed;
            if (typeof state?.vulnerabilitiesLimit === 'number') this.vulnerabilitiesLimit = state.vulnerabilitiesLimit;
            if (typeof state?.showUrgent === 'boolean') this.showUrgent = state.showUrgent;
            if (typeof state?.showNotable === 'boolean') this.showNotable = state.showNotable;
            if (typeof state?.statusFilter === 'string') this.statusFilter = state.statusFilter;
        } catch (_) {}
    }
    detailsModal: boolean = false;
    selectedRowId: number | null = null;

    bulkActionMode: boolean = false;
    selectedFindings: number[] = [];

    // New properties for loading indicators and limits
    vulnerabilitiesLoading: boolean = false;
    vulnerabilitiesLimit: number = 15;

    scanInfoLoading: boolean = false;
    scanInfoLimit: number = 15;

    componentsLimit: number = 10;

    // Search filter for Scan Info
    scanInfoFilter: string = '';

    // New properties for team change functionality
    changeTeamModalVisible: boolean = false;
    confirmationModalVisible: boolean = false;
    confirmationText: string = '';
    availableTeams: Team[] = [];
    selectedNewTeamId: number | null = null;

    jiraEnabled: boolean = false;
    teamIdForJira: number | null = null;

    findingDetails: FindingDetails | null = null;
    findingGroups: FindingGroup[] = [];
    selectedGroupIndex = -1;
    selectedGroup: FindingGroup | null = null;
    activeTab = 0;
    visitedTabs = new Set<number>([0]);
    findingsVersion = 0;
    private findingLoad?: Subscription;

    constructor(
        public iconSet: IconSetService,
        private repoService: RepoService,
        private cloudSubscriptionService: CloudSubscriptionService,
        private authService: AuthService,
        private router: Router,
        private route: ActivatedRoute,
        private cdr: ChangeDetectorRef,
        private datePipe: DatePipe,
        private teamService: TeamService,
        private teamFindingsService: TeamFindingsService,
        private jiraService: JiraService,
        private assetStatsService: AssetStatsService,
        private repositoryListService: RepositoryListService
    ) {
        iconSet.icons = {...brandSet, ...freeSet};

        this.applyFilters(); // Apply initial filters to exclude Removed and Suppressed
    }

    ngAfterViewInit() {
        //this.cdr.detectChanges();
    }

    ngOnInit(): void {
        // @ts-ignore
        this.userRole = localStorage.getItem('userRole');
        this.cdr.detectChanges();

        this.route.paramMap.subscribe((params) => {
            this.teamId = params.get('id') || '';
            this.teamIdForJira = +this.teamId || null;
            this.checkJiraConfig();
        });
        this.route.queryParamMap.subscribe(params => {
            const raw = params.get('finding');
            this.applyFindingParam(raw ? +raw : null);
        });
        this.authService.hc().subscribe({
            next: () => {
                // Health check passed, proceed with loading the dashboard
            },
            error: () => {
                this.router.navigate(['/login']);
            },
        });
        this.loadTeamInfo();
        this.loadCodeReposAndCloudSubscriptionsInfo();
        this.loadFindingStats();
    }

    loadTeamInfo() {
        this.teamService.getTeam(this.teamId).subscribe({
            next: (response) => {
                this.teamData = response;
            },
            error: (error: any) => {
                console.error('Error loading teams:', error);
            }
        });
    }

    loadCodeReposAndCloudSubscriptionsInfo() {
        this.scanInfoLoading = true;

        const reposObservable = this.repoService.getReposByTeam(+this.teamId);
        const cloudSubscriptionsObservable = this.cloudSubscriptionService.getCloudSubscriptionsByTeam(+this.teamId);

        forkJoin([reposObservable, cloudSubscriptionsObservable]).subscribe({
            next: ([reposResponse, cloudSubscriptionsResponse]) => {
                this.reposData = Array.isArray(reposResponse) ? reposResponse : [];
                this.cloudSubscriptionsData = Array.isArray(cloudSubscriptionsResponse) ? cloudSubscriptionsResponse : [];

                this.scanInfos = this.reposData.flatMap((item: any) =>
                    (item.scanInfos || []).map((scanInfo: any) => ({ ...scanInfo, target: item.target }))
                );

                this.cloudScanInfos = this.cloudSubscriptionsData.flatMap((item: any) =>
                    (item.cloudScanInfos || []).map((cloudScanInfo: any) => ({ ...cloudScanInfo, target: item.external_project_name }))
                );

                this.allScanInfos = [...this.scanInfos, ...this.cloudScanInfos];


                this.scanInfoLoading = false;
                this.checkScanStatus();
            },
            error: () => {
                this.scanInfoLoading = false;
            }
        });
    }

    private checkScanStatus() {
        const reposRunning = Array.isArray(this.reposData) && this.reposData.some(repo =>
            repo.sast === 'RUNNING' ||
            repo.sca === 'RUNNING' ||
            repo.secrets === 'RUNNING' ||
            repo.iac === 'RUNNING' ||
            repo.gitlab === 'RUNNING' ||
            repo.dast === 'RUNNING'
        );

        const cloudRunning = Array.isArray(this.cloudSubscriptionsData) &&
            this.cloudSubscriptionsData.some(cloud => cloud.scan_status === 'RUNNING');

        this.scanRunning = reposRunning || cloudRunning;
    }

    loadFindings() {
        this.vulnerabilitiesLoading = true;
        this.teamFindingsService.getFindingsByTeam(+this.teamId).subscribe({
            next: (response) => {
                this.vulns = (response || []).map((v: any, i: number) => ({ ...v, __idx: i }));
                this.filteredVulns = [...this.vulns];
                this.counts = this.countFindings(this.vulns);
                this.checkForSpecialFindings();
                this.applyFilters();
                this.vulnerabilitiesLoading = false;
            },
            error: () => {
                this.vulnerabilitiesLoading = false;
            }
        });
    }

    loadFindingStats() {
        // Code and cloud findings of the team together, from the statistics API.
        this.assetStatsService.load({ teamIds: [+this.teamId] }, ['CODE', 'CLOUD']).subscribe({
            next: (stats) => {
                this.assetStats = stats;
                this.prepareChartData();
            },
            error: (error) => {
                console.error('Error loading team finding stats:', error);
            },
        });
    }

    loadSourceStats() {
        this.teamFindingsService.getTeamFindingSourceStats(+this.teamId).subscribe({
            next: (response) => {
                this.sourceStats = response;
                this.chartPieData = {
                    labels: ['SAST', 'SCA', 'Secrets', 'IaC', 'GitLab', 'Cloud'],
                    datasets: [
                        {
                            data: [
                                this.sourceStats.sast,
                                this.sourceStats.sca,
                                this.sourceStats.secrets,
                                this.sourceStats.iac,
                                this.sourceStats.gitlab,
                                this.sourceStats.cloud
                            ],
                            backgroundColor: [
                                '#FF6384',
                                '#36A2EB',
                                '#3eabb7',
                                '#FFCE12',
                                '#CF78DCFF',
                            ],
                            hoverBackgroundColor: [
                                '#FF6384',
                                '#36A2EB',
                                '#449a77',
                                '#FFCE12',
                                '#CF78DCFF',
                            ],
                        },
                    ],
                };
            },
        });
    }
    get randomData() {
        return Math.round(Math.random() * 100);
    }

    toggleToast() {
        this.visible = !this.visible;
    }

    click(row: Vulnerability) {
        this.selectedRowId = row.id;
        this.detailsModal = true;
        this.teamFindingsService.getFindingByTeam(+this.teamId, this.selectedRowId).subscribe({
            next: (response) => {
                this.singleVuln = response;
                this.cdr.markForCheck();
            },
        });
    }

    updateFilterName(event: any) {
        const val = event.target.value.toLowerCase();
        this.filters['name'] = val;
        this.applyFilters();
        this.saveFilterState();
    }

    updateFilterLocation(event: any) {
        const val = (event?.target?.value ?? '').toString().toLowerCase();
        this.filters['location'] = val;
        this.applyFilters();
        this.saveFilterState();
    }

    updateFilterComponent(event: any) {
        const val = event.target.value.toLowerCase();
        this.filters['component_name'] = val;
        this.applyFilters();
        this.saveFilterState();
    }

    updateFilterSource(event: any) {
        const val = event.target.value;
        this.filters['source'] = val;
        this.applyFilters();
        this.saveFilterState();
    }

    updateFilterStatus(event: any) {
        const valRaw = event.target.value;
        const val = (valRaw || '').toUpperCase();
        this.filters['status'] = val;
        this.statusFilter = val;

        // Auto-toggle show flags based on selected status (repo parity)
        if (val === 'SUPPRESSED' || val === 'SUPRESSED') {
            this.showSuppressed = true;
            this.showRemoved = false;
        } else if (val === 'REMOVED') {
            this.showRemoved = true;
            this.showSuppressed = false;
        } else if (val === 'NEW' || val === 'EXISTING' || val === '') {
            this.showRemoved = false;
            this.showSuppressed = false;
        }

        this.applyFilters();
        this.saveFilterState();
    }

    updateFilterSeverity(event: any) {
        const val = event.target.value;
        this.filters['severity'] = val;
        this.applyFilters();
        this.saveFilterState();
    }

    toggleShowUrgent(event: any) {
        this.showUrgent = !!event?.target?.checked;
        if (this.showUrgent) {
            this.showNotable = false;
        }
        this.applyFilters();
        this.saveFilterState();
    }

    toggleShowNotable(event: any) {
        this.showNotable = !!event?.target?.checked;
        if (this.showNotable) {
            this.showUrgent = false;
        }
        this.applyFilters();
        this.saveFilterState();
    }

    checkForSpecialFindings(): void {
        this.hasUrgentFindings = this.vulns.some(v => v.urgency === 'urgent' && v.status !== 'REMOVED' && v.status !== 'SUPRESSED');
        this.hasNotableFindings = this.vulns.some(v => v.urgency === 'notable' && v.status !== 'REMOVED' && v.status !== 'SUPRESSED');
    }

    private sortByUrgencyThenOriginal(rows: any[]): any[] {
        const prio = (u?: string) => (u === 'urgent' ? 0 : u === 'notable' ? 1 : 2);
        return rows.sort((a, b) => {
            const pa = prio(a.urgency);
            const pb = prio(b.urgency);
            if (pa !== pb) return pa - pb;
            const ia = typeof a.__idx === 'number' ? a.__idx : 0;
            const ib = typeof b.__idx === 'number' ? b.__idx : 0;
            return ia - ib;
        });
    }

    toggleShowRemoved(event: any) {
        this.showRemoved = event.target.checked;
        this.applyFilters();
        this.saveFilterState();
    }

    toggleShowSuppressed(event: any) {
        this.showSuppressed = event.target.checked;
        this.applyFilters();
        this.saveFilterState();
    }

    applyFilters() {
        this.filteredVulns = this.vulns.filter((vuln) => {
            const matchesFilters = Object.keys(this.filters).every((key) => {
                const filterValue = this.filters[key];
                if (!filterValue) return true;

                const fv = filterValue.toString().toLowerCase();

                // exact-match keys
                if (key === 'source' || key === 'status' || key === 'severity' || key === 'urgency') {
                    const v = (vuln as any)[key];
                    return typeof v === 'string' && v.toLowerCase() === fv;
                }

                // location: match file path OR repoUrl (contains check)
                if (key === 'location') {
                    const loc = (vuln as any).location ? (vuln as any).location.toString().toLowerCase() : '';
                    const repo = (vuln as any).repoUrl ? (vuln as any).repoUrl.toString().toLowerCase() : '';
                    return loc.includes(fv) || repo.includes(fv);
                }

                // default: contains check on the raw field
                const raw = (vuln as any)[key];
                if (raw === undefined || raw === null) return false;
                return raw.toString().toLowerCase().includes(fv);
            });

            // Normalize status for checks
            const statusUpper = (vuln.status || '').toUpperCase();
            const isRemoved = statusUpper === 'REMOVED';
            const isSuppressed = statusUpper === 'SUPPRESSED' || statusUpper === 'SUPRESSED';

            const matchesStatus = (this.showRemoved || !isRemoved) && (this.showSuppressed || !isSuppressed);

            // Urgency toggles
            const matchesUrgency = () => {
                if (this.showUrgent) return vuln.urgency === 'urgent';
                if (this.showNotable) return vuln.urgency === 'notable';
                return true;
            };

            return matchesFilters && matchesStatus && matchesUrgency();
        });

        // Default sort: urgency first, then original index
        this.sortByUrgencyThenOriginal(this.filteredVulns);
        this.saveFilterState();
    }

    get lastScanIso(): string | null {
        const dates = (this.allScanInfos || []).map((scan: { insertedDate?: string }) => scan.insertedDate).filter(Boolean) as string[];
        return dates.length ? dates.reduce((latest, date) => date > latest ? date : latest) : null;
    }

    onTabChange(key: string | number | undefined): void {
        if (typeof key === 'number') {
            this.activeTab = key;
            this.visitedTabs.add(key);
        }
    }

    onFocus(focus: RepositoryFocus): void {
        this.onTabChange(0);
        this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { quick: focus === 'open' ? null : focus, status: null, severity: null, q: null, source: null },
            queryParamsHandling: 'merge',
            replaceUrl: true,
        });
        document.querySelector('app-repository-findings')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }

    onViewFindingGroup(event: { group: FindingGroup; groups: FindingGroup[]; index: number }): void {
        this.findingGroups = event.groups;
        this.selectedGroupIndex = event.index;
        this.openGroupAt(event.index >= 0 ? event.index : 0, event.group);
    }

    onNavigateGroup(offset: number): void {
        const target = this.selectedGroupIndex + offset;
        if (target < 0 || target >= this.findingGroups.length) {
            return;
        }
        this.openGroupAt(target);
    }

    onSelectGroupInstance(instanceId: number): void {
        this.showFinding(instanceId, false);
    }

    private openGroupAt(index: number, fallbackGroup?: FindingGroup): void {
        const group = this.findingGroups[index] ?? fallbackGroup;
        if (!group) {
            return;
        }
        const wasOpen = this.detailsModal;
        this.selectedGroupIndex = index;
        this.selectedGroup = group;
        this.showFinding(group.representative.id, !wasOpen);
    }

    private showFinding(findingId: number, addHistory: boolean): void {
        this.selectedRowId = findingId;
        this.detailsModal = true;
        this.loadFinding(findingId);
        this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { finding: findingId },
            queryParamsHandling: 'merge',
            replaceUrl: !addHistory,
        });
    }

    private applyFindingParam(findingId: number | null): void {
        if (findingId === null) {
            this.detailsModal = false;
            return;
        }
        if (findingId === this.selectedRowId && this.detailsModal) {
            return;
        }
        const index = this.findingGroups.findIndex(group => group.ids.includes(findingId));
        this.selectedGroupIndex = index;
        this.selectedGroup = index >= 0 ? this.findingGroups[index] : null;
        this.selectedRowId = findingId;
        this.detailsModal = true;
        this.loadFinding(findingId);
    }

    private loadFinding(findingId: number): void {
        this.findingLoad?.unsubscribe();
        this.findingLoad = this.repositoryListService.teamFinding(+this.teamId, findingId).subscribe({
            next: details => this.findingDetails = details,
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'This finding could not be loaded.';
                this.visible = true;
                this.closeModal();
            }
        });
    }

    refreshFindings(): void {
        this.findingsVersion++;
        this.loadFindingStats();
    }

    handleDetailsModal(visible: boolean): void {
        if (!visible && this.detailsModal) {
            this.closeModal();
        }
    }

    closeModal(): void {
        this.detailsModal = false;
        if (this.route.snapshot.queryParamMap.has('finding')) {
            this.router.navigate([], {
                relativeTo: this.route,
                queryParams: { finding: null },
                queryParamsHandling: 'merge',
                replaceUrl: true,
            });
        }
    }

    suppressListed(findingIds: number[]): void {
        if (!findingIds.length) {
            return;
        }
        this.teamFindingsService.suppressMultipleTeamFindings(+this.teamId, findingIds).subscribe({
            next: () => {
                this.toastStatus = 'success';
                this.toastMessage = `Suppressed ${findingIds.length} ${findingIds.length === 1 ? 'finding' : 'findings'}`;
                this.visible = true;
                this.refreshFindings();
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Failed to suppress selected findings';
                this.visible = true;
            }
        });
    }

    suppressFromPanel(event: { reason: string; days: number | null }): void {
        if (!this.selectedRowId) {
            return;
        }
        this.teamFindingsService.supressFinding(+this.teamId, this.selectedRowId, event.reason, event.days).subscribe({
            next: () => {
                this.toastStatus = 'success';
                this.toastMessage = 'Successfully suppressed finding';
                this.visible = true;
                this.refreshFindings();
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Failed to suppress the finding';
                this.visible = true;
            }
        });
    }

    onFindingSuppressed(): void {
        this.toastStatus = 'success';
        this.toastMessage = 'Successfully suppressed finding';
        this.visible = true;
    }


    refreshData() {
        alert('clicked');
    }

    suppressFinding() {
        // Implement your logic to handle the suppression of the finding here
        console.log( this.suppressReason)
        if (this.selectedRowId && this.suppressReason) {
            this.teamFindingsService
                .supressFinding(+this.teamId, this.selectedRowId, this.suppressReason)
                .subscribe({
                    next: (response) => {
                        this.toastStatus = 'success';
                        this.toastMessage = 'Successfully Suppressed finding';
                        this.toggleToast();
                        this.loadFindings();
                    },
                });
        }
        console.log(this.teamId, this.selectedRowId, this.suppressReason)
        this.closeModal();
        this.applyFilters();
    }

    position = 'top-end';
    visible = false;
    percentage = 0;
    toastMessage: string = '';
    toastStatus: string = '';

    // toggleToast() {
    //     this.visible = !this.visible;
    // }
    onVisibleChange($event: boolean) {
        this.visible = $event;
        this.percentage = !this.visible ? 0 : this.percentage;
    }


    reactivateFinding() {
        if (this.selectedRowId) {
            this.teamFindingsService
                .reActivateFinding(+this.teamId, this.selectedRowId)
                .subscribe({
                    next: (response) => {
                        this.toastStatus = 'success';
                        this.toastMessage = 'Successfully Re-Activated finding';
                        this.toggleToast();
                        this.loadFindings();
                        this.refreshFindings();
                    },
                });
        }
        this.closeModal();
    }

    countFindings(vulnerabilities: Vulnerability[]) {
        const counts = {
            critical: 0,
            high: 0,
            rest: 0,
            urgent: 0,
            notable: 0,
        };

        vulnerabilities.forEach((vuln) => {
            if (vuln.status === 'EXISTING' || vuln.status === 'NEW') {
                // Severity counts
                if (vuln.severity === 'CRITICAL') {
                    counts.critical++;
                } else if (vuln.severity === 'HIGH') {
                    counts.high++;
                } else {
                    counts.rest++;
                }

                // Urgency counts
                if (vuln.urgency === 'urgent') {
                    counts.urgent++;
                } else if (vuln.urgency === 'notable') {
                    counts.notable++;
                }
            }
        });

        return counts;
    }

    //
    // groupAppDataTypesByCategory(appDataTypes: AppDataType[]): GroupedAppDataType[] {
    //     const categoryGroupMap: { [key: string]: AppDataType[] } = {};
    //
    //     appDataTypes.forEach((appDataType) => {
    //         appDataType.categoryGroups.forEach((categoryGroup) => {
    //             if (!categoryGroupMap[categoryGroup]) {
    //                 categoryGroupMap[categoryGroup] = [];
    //             }
    //
    //             // Check if appDataType already exists in the category group based on a unique property
    //             const isDuplicate = categoryGroupMap[categoryGroup].some(
    //                 (existingAppDataType) =>
    //                     existingAppDataType.id === appDataType.id ||
    //                     existingAppDataType.name === appDataType.name
    //             );
    //
    //             if (!isDuplicate) {
    //                 categoryGroupMap[categoryGroup].push(appDataType);
    //             }
    //         });
    //     });
    //
    //     return Object.keys(categoryGroupMap).map((categoryGroup) => ({
    //         categoryGroup,
    //         appDataTypes: categoryGroupMap[categoryGroup],
    //     }));
    // }
    //
    // toggleAccordion(index: number): void {
    //     this.isAccordionVisible[index] = !this.isAccordionVisible[index];
    // }
    //
    // getKeys(obj: any): string[] {
    //     return Object.keys(obj);
    // }

    prepareChartData() {
        const days = this.assetStats?.days ?? [];
        if (days.length === 0) {
            return;
        }
        const labels = days.map(day => this.datePipe.transform(day, 'MMM dd, yyyy') || day);
        const openOf = (...sources: string[]) => days.map((_, index) =>
            sources.reduce((sum, source) => sum + (this.assetStats?.bySource[source]?.[index] ?? 0), 0));

        const datasets = [
            {
                label: 'SAST',
                data: openOf('SAST'),
                backgroundColor: 'rgba(220, 220, 220, 0.2)',
                borderColor: 'rgba(220, 220, 220, 1)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            },
            {
                label: 'SCA',
                data: openOf('SCA'),
                backgroundColor: 'rgba(151, 187, 205, 0.2)',
                borderColor: 'rgb(71, 180, 234)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            },
            {
                label: 'IaC',
                data: openOf('IAC'),
                backgroundColor: 'rgba(255, 159, 64, 0.2)',
                borderColor: 'rgba(255, 159, 64, 1)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            },
            {
                label: 'Secrets',
                data: openOf('SECRETS'),
                backgroundColor: 'rgba(54, 162, 235, 0.2)',
                borderColor: 'rgba(54, 162, 235, 1)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            },
            {
                label: 'GitLab',
                data: openOf('GITLAB_SCANNER'),
                backgroundColor: 'rgba(255,60,68,0.76)',
                borderColor: 'rgb(237,104,60)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            },
            {
                label: 'Cloud',
                data: openOf('CLOUD_SCANNER', 'CLOUD_ISSUE'),
                backgroundColor: 'rgba(75, 192, 192, 0.2)',
                borderColor: 'rgba(75, 192, 192, 1)',
                borderWidth: 2,
                tension: 0.4,
                fill: true
            }
        ];

        this.chartLineData = {
            labels,
            datasets
        };
    }

    getLastOpenedFindings(): number {
        return this.assetStats?.open ?? 0;
    }

    getLastRemovedFinding(): number {
        return this.assetStats?.fixed ?? 0;
    }

    getLastFixTime(): number {
        return Math.round(this.assetStats?.mttrDays ?? 0);
    }

    getLastRevievedFinding(): number {
        return this.assetStats?.suppressed ?? 0;
    }

    //
    // updateFilterGroup(event: any) {
    //     const val = event.target.value.toLowerCase();
    //     this.filtersNew['group'] = val;
    //     this.applyFiltersNew();
    // }
    //
    // updateFilterNameNew(event: any) {
    //     const val = event.target.value.toLowerCase();
    //     this.filtersNew['name'] = val;
    //     this.applyFiltersNew();
    // }
    //
    // updateFilterVersion(event: any) {
    //     const val = event.target.value.toLowerCase();
    //     this.filtersNew['version'] = val;
    //     this.applyFiltersNew();
    // }
    //
    // applyFiltersNew() {
    //     this.filteredComponents = this.reposData?.components.filter(
    //         (component: { groupid: string; name: string; version: string }) => {
    //             return (
    //                 (!this.filtersNew['group'] ||
    //                     component.groupid?.toLowerCase().includes(this.filtersNew['group'])) &&
    //                 (!this.filtersNew['name'] ||
    //                     component.name?.toLowerCase().includes(this.filtersNew['name'])) &&
    //                 (!this.filtersNew['version'] ||
    //                     component.version?.toLowerCase().includes(this.filtersNew['version']))
    //             );
    //         }
    //     );
    // }
    //
    // protected readonly JSON = JSON;
    //
    // runScan() {
    //     this.repoService.runScan(+this.repoId).subscribe({
    //         next: (response) => {
    //             this.toastStatus = 'success';
    //             this.toastMessage = 'Successfully requested a scan';
    //             this.toggleToast();
    //             this.loadRepoInfo();
    //         },
    //     });
    // }
    //
    toggleBulkAction() {
        this.bulkActionMode = !this.bulkActionMode;
        if (!this.bulkActionMode) {
            this.selectedFindings = [];
        }
    }

    onSelectFinding(id: number, event: any) {
        if (event.target.checked) {
            if (!this.selectedFindings.includes(id)) {
                this.selectedFindings.push(id);
            }
        } else {
            this.selectedFindings = this.selectedFindings.filter(
                (findingId) => findingId !== id
            );
        }
    }

    isSelected(id: number): boolean {
        return this.selectedFindings.includes(id);
    }

    selectAllFindings(event: any) {
        if (event.target.checked) {
            this.selectedFindings = this.filteredVulns.map((vuln) => vuln.id);
        } else {
            this.selectedFindings = [];
        }
    }

    suppressSelectedFindings() {
        console.log('Selected Findings IDs:', this.selectedFindings);
        // Implement suppression logic here
        if (this.selectedFindings.length > 0) {
            const suppressReason = 'FALSE_POSITIVE'; // As per your requirement
            this.teamFindingsService
                .suppressMultipleTeamFindings(+this.teamId, this.selectedFindings)
                .subscribe({
                    next: (response) => {
                        this.toastStatus = 'success';
                        this.toastMessage = 'Successfully Suppressed selected findings';
                        this.toggleToast();
                        this.loadFindings();
                        // Reset selections
                        this.selectedFindings = [];
                        this.bulkActionMode = false;
                    },
                    error: (error) => {
                        this.toastStatus = 'danger';
                        this.toastMessage = 'Failed to suppress selected findings';
                        this.toggleToast();
                    },
                });
        }
    }
    //
    // // Scan Info Filter Methods
    // updateScanInfoFilter(event: any) {
    //     const val = event.target.value.toLowerCase();
    //     this.scanInfoFilter = val;
    //     this.applyScanInfoFilter();
    // }
    //
    // applyScanInfoFilter() {
    //     this.scanInfosFiltered = this.scanInfos.filter((scanInfo) => {
    //         return (
    //             scanInfo.codeRepoBranch.name.toLowerCase().includes(this.scanInfoFilter) ||
    //             scanInfo.commitId.toLowerCase().includes(this.scanInfoFilter)
    //         );
    //     });
    // }
    newComment: string = '';
    isAddingComment: boolean = false;

    addComment() {
        const assetId = this.findingDetails?.finding.assetId;
        if (!this.newComment?.trim() || this.isAddingComment || this.selectedRowId === null || !assetId) {
            return;
        }
        const findingId = this.selectedRowId;
        this.isAddingComment = true;
        this.repoService.addComment(assetId, findingId, this.newComment.trim()).subscribe({
            next: () => {
                this.newComment = '';
                this.loadFinding(findingId);
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Error adding comment';
                this.visible = true;
            },
            complete: () => {
                this.isAddingComment = false;
            }
        });
    }


    getRepositoryLink(): string {
        if (!this.singleVuln?.vulnsResponseDto?.location) {
            return '#';
        }
        const id = this.singleVuln.vulnsResponseDto.id;
        const target = this.vulns.find(finding => finding.id == id)?.component_name;
        const repoUrl = this.reposData.find(repo => repo.target == target)?.repo_url;

        if (!repoUrl) return '#';

        return repoUrl;
    }

    getFormattedLocation(): string {
        if (!this.singleVuln?.vulnsResponseDto?.location) {
            return 'Location not available';
        }

        const location = this.singleVuln.vulnsResponseDto.location;
        // Extract file path and line number
        const match = location.match(/(.*):(\d+)/);
        if (!match) return location;

        const [, filePath, lineNumber] = match;
        // Show only the filename and line number for display
        const fileName = filePath.split('/').pop();
        return `${fileName}:${lineNumber}`;

    }

    clearVulnerabilityFilters(): void {
        this.filters = {
            actions: '',
            name: '',
            location: '',
            source: '',
            status: '',
            severity: '',
            dates: '',
        };
        this.showRemoved = false;
        this.showSuppressed = false;
        this.showUrgent = false;
        this.showNotable = false;
        this.statusFilter = '';
        this.applyFilters();
        this.saveFilterState();
    }

    // openChangeTeamModal() {
    //     // Load available teams first
    //     this.teamService.get().subscribe({
    //         next: (teams: Team[]) => {
    //             this.availableTeams = teams.filter(team => team.id !== this.reposData?.team?.id);
    //             this.changeTeamModalVisible = true;
    //         },
    //         error: (error: any) => {
    //             this.toastStatus = 'danger';
    //             this.toastMessage = 'Error loading teams';
    //             this.toggleToast();
    //         }
    //     });
    // }
    //
    // executeTeamChange() {
    //     if (this.confirmationText === 'accept' && this.selectedNewTeamId) {
    //         this.repoService.changeTeam(this.reposData.id, this.selectedNewTeamId).subscribe({
    //             next: () => {
    //                 this.toastStatus = 'success';
    //                 this.toastMessage = 'Team changed successfully';
    //                 this.toggleToast();
    //                 this.loadRepoInfo();
    //             },
    //             error: (error: any) => {
    //                 this.toastStatus = 'danger';
    //                 this.toastMessage = error.error?.message || 'Error changing team';
    //                 this.toggleToast();
    //             },
    //             complete: () => {
    //                 this.confirmationModalVisible = false;
    //                 this.confirmationText = '';
    //                 this.selectedNewTeamId = null;
    //             }
    //         });
    //     }
    // }
    // closeChangeTeamModal() {
    //     this.changeTeamModalVisible = false;
    //     this.selectedNewTeamId = 0;
    // }
    //
    // confirmTeamChange() {
    //     this.changeTeamModalVisible = false;
    //     this.confirmationModalVisible = true;
    // }
    //
    // closeConfirmationModal() {
    //     this.confirmationModalVisible = false;
    //     this.confirmationText = '';
    // }

    // ============ JIRA Integration ============

    private checkJiraConfig(): void {
        if (this.teamIdForJira) {
            this.jiraService.getConfiguration(this.teamIdForJira).subscribe({
                next: (config) => {
                    this.jiraEnabled = config?.configured || false;
                },
                error: () => {
                    this.jiraEnabled = false;
                }
            });
        }
    }

    createJiraTicket(findingId: number): void {
        if (!this.teamIdForJira) return;
        this.jiraService.createTicket(this.teamIdForJira, findingId).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = 'JIRA ticket created: ' + (response?.message || '');
                this.visible = true;
                this.loadFindings();
                this.refreshFindings();
                if (this.selectedRowId === findingId) {
                    this.loadFinding(findingId);
                }
            },
            error: (error) => {
                this.toastStatus = 'danger';
                this.toastMessage = error?.error?.message || 'Error creating JIRA ticket';
                this.visible = true;
            }
        });
    }

    createJiraTicketsBulk(findingIds: number[]): void {
        if (!this.teamIdForJira || findingIds.length === 0) return;
        this.jiraService.createTicketsBulk(this.teamIdForJira, findingIds).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = response.message;
                this.visible = true;
                this.loadFindings();
                this.refreshFindings();
                this.bulkActionMode = false;
                this.selectedFindings = [];
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Error creating JIRA tickets';
                this.visible = true;
            }
        });
    }
}