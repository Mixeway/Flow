import { AssetStats, AssetStatsService } from '../../service/AssetStatsService';
import { RepositoryListService } from '../../service/RepositoryListService';
import { FindingDetails, FindingGroup } from '../../model/repository-findings.models';
import { RepositoryFindingsComponent } from '../show-repo/repository-findings/repository-findings.component';
import { RepositoryOverviewComponent } from '../show-repo/repository-overview/repository-overview.component';
import { VulnerabilityDetailsComponent } from '../show-repo/vulnerability-details/vulnerability-details.component';
import { AssetGlanceComponent } from '../shared/asset-glance/asset-glance.component';
import { ScanHistoryComponent } from '../shared/scan-history/scan-history.component';
import { RepositoryFocus } from '../show-repo/repository-info/repository-info.component';
import { Subscription } from 'rxjs';
import {
    AfterViewInit,
    ChangeDetectorRef,
    Component,
    OnInit,
    ViewEncapsulation,
} from '@angular/core';
import {NgxDatatableModule} from '@swimlane/ngx-datatable';
import {DatePipe, NgClass, NgForOf, NgIf} from '@angular/common';
import {CloudSubscriptionService} from '../../service/CloudSubscriptionService';
import {AuthService} from '../../service/AuthService';
import {TeamService} from "../../service/TeamService";
import {ActivatedRoute, Router, RouterLink} from '@angular/router';
import {FindingDTO, SingleFindingDTO} from '../../model/FindingDTO';
import {FormsModule} from '@angular/forms';
import {
    AccordionButtonDirective,
    AccordionComponent,
    AccordionItemComponent,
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
    ListGroupDirective,
    ListGroupItemDirective,
    ModalBodyComponent,
    ModalComponent,
    ModalFooterComponent,
    ModalHeaderComponent,
    ModalTitleDirective,
    ProgressComponent,
    RowComponent,
    SpinnerComponent,
    ProgressBarComponent,
    TabDirective,
    TabPanelComponent,
    TabsComponent,
    TabsContentComponent,
    TabsListComponent,
    TemplateIdDirective,
    ToastBodyComponent,
    ToastComponent,
    ToasterComponent,
    ToastHeaderComponent,
    TooltipDirective,
    WidgetStatCComponent,
    WidgetStatFComponent
} from "@coreui/angular";
import {ChartjsComponent} from "@coreui/angular-chartjs";
import {IconComponent, IconDirective, IconSetService} from "@coreui/icons-angular";
import {MarkdownModule, provideMarkdown} from "ngx-markdown";
import {
    brandSet,
    cilArrowRight,
    cilBug,
    cilBurn,
    cilCenterFocus,
    cilChartPie,
    cilCommentSquare, cilGraph, cilMagnifyingGlass, cilTrash, cilVolumeOff,
    freeSet
} from "@coreui/icons";
import {ChartData, ChartOptions} from "chart.js";
import {CloudSubscriptionInfoComponent} from "./cloud-subscription-info/cloud-subscription-info.component";
import {CloudVulnerabilitySummaryComponent} from "./cloud-vulnerability-summary/cloud-vulnerability-summary.component";
import {CloudVulnerabilitiesTableComponent} from "./cloud-vulnerabilities-table/cloud-vulnerabilities-table.component";
import {CloudVulnerabilityDetailsComponent} from "./cloud-vulnerability-details/cloud-vulnerability-details.component";
import {
    TeamVulnerabilitiesTableComponent
} from "../show-team/team-vulnerabilities-table/team-vulnerabilities-table.component";
import _default from "chart.js/dist/core/core.interaction";
import dataset = _default.modes.dataset;

interface Vulnerability {
    id: number;
    name: string;
    source: string;
    location: string;
    severity: string;
    inserted: string;
    last_seen: string;
    status: string;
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

export interface CloudSubscriptionFindingStats {
    id: number;
    dateInserted: string;
    criticalFindings: number;
    highFindings: number;
    openedFindings: number;
    removedFindings: number;
    averageFixTime: number;
}

@Component({
    selector: 'app-show-cloud-subscription',
    standalone: true,
    imports: [
        NgxDatatableModule,
        DatePipe,
        NgForOf,
        NgIf,
        FormsModule,
        CardBodyComponent,
        FormCheckComponent,
        ColComponent,
        RowComponent,
        CardHeaderComponent,
        CardComponent,
        TabPanelComponent,
        TabsContentComponent,
        TabsListComponent,
        TabDirective,
        WidgetStatFComponent,
        AccordionButtonDirective,
        AccordionComponent,
        AccordionItemComponent,
        AlertComponent,
        BadgeComponent,
        ButtonDirective,
        CardFooterComponent,
        ChartjsComponent,
        FormCheckInputDirective,
        FormCheckLabelDirective,
        FormLabelDirective,
        FormSelectDirective,
        IconComponent,
        IconDirective,
        InputGroupComponent,
        InputGroupTextDirective,
        ListGroupDirective,
        ListGroupItemDirective,
        MarkdownModule,
        ModalComponent,
        ModalFooterComponent,
        ModalHeaderComponent,
        ModalTitleDirective,
        ProgressComponent,
        ProgressBarComponent,
        SpinnerComponent,
        TabsComponent,
        TemplateIdDirective,
        ToastBodyComponent,
        ToastComponent,
        ToastHeaderComponent,
        ToasterComponent,
        WidgetStatCComponent,
        ModalBodyComponent,
        TooltipDirective,
        CloudSubscriptionInfoComponent,
        CloudVulnerabilitySummaryComponent,
        CloudVulnerabilitiesTableComponent,
        CloudVulnerabilityDetailsComponent,
        NgClass,
        TeamVulnerabilitiesTableComponent,
        RouterLink,
        RepositoryFindingsComponent,
        RepositoryOverviewComponent,
        VulnerabilityDetailsComponent,
        AssetGlanceComponent,
        ScanHistoryComponent,
    ],
    templateUrl: './show-cloud-subscription.component.html',
    styleUrls: ['./show-cloud-subscription.component.scss'],
    providers: [DatePipe, provideMarkdown()],
    encapsulation: ViewEncapsulation.None,
})
export class ShowCloudSubscriptionComponent implements OnInit, AfterViewInit {
    cloudSubscriptionData: any;
    id: string = '';
    findings: FindingDTO | undefined;
    singleVuln: SingleFindingDTO | undefined;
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
    findingsCounts: any = { critical: 0, high: 0, rest: 0 };
    issuesCounts: any = { critical: 0, high: 0, rest: 0 };
    counts: any = { critical: 0, high: 0, rest: 0 };

    vulns: Vulnerability[] = [];
    issues: Vulnerability[] = [];
    filteredVulns = [...this.vulns];
    filteredIssues = [...this.issues];

    /** Backlog of the last 30 days and headline numbers, from the statistics API. */
    assetStats: AssetStats | null = null;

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
                stacked: true,
            },
        },
    };

    chartLineData: ChartData = {
        labels: [],
        datasets: [
            {
                label: 'Cloud Scan',
                backgroundColor: 'rgba(220, 220, 220, 0.2)',
                borderColor: 'rgba(220, 220, 220, 1)',
                pointBackgroundColor: 'rgba(220, 220, 220, 1)',
                pointBorderColor: '#fff',
                data: [],
            }
        ],
    };


    filters: { [key: string]: string } = {
        actions: '',
        name: '',
        location: '',
        source: '',
        status: '',
        severity: '',
        dates: '',
    };

    issuesFilters: { [key: string]: string } = {
        actions: '',
        name: '',
        location: '',
        source: '',
        status: '',
        severity: '',
        dates: '',
    };

    statusFilter: string = '';
    statusIssuesFilter: string = '';

    showRemoved: boolean = false;
    showIssuesRemoved: boolean = false;
    detailsModal: boolean = false;
    selectedRowId: number | null = null;

    cloudScanInfosLoading: boolean = false;
    cloudScanInfoLimit: number = 15;

    vulnerabilitiesLoading: boolean = false;
    vulnerabilitiesLimit: number = 15;

    issuesLoading: boolean = false;
    issuesLimit: number = 15;

    scanRunning: boolean = false;
    userRole: string = 'USER';

    changeTeamModalVisible: boolean = false;
    confirmationModalVisible: boolean = false;
    confirmationText: string = '';
    availableTeams: Team[] = [];
    selectedNewTeamId: number | null = null;

    cloudScanInfos: any[] = [];

    // Comment properties
    newComment: string = '';
    isAddingComment: boolean = false;
    findingDetails: FindingDetails | null = null;
    findingGroups: FindingGroup[] = [];
    selectedGroupIndex = -1;
    selectedGroup: FindingGroup | null = null;
    activeTab = 0;
    visitedTabs = new Set<number>([0]);
    findingsVersion = 0;
    private findingLoad?: Subscription;

    private filterUiSnapshot: {
        filters: { [key: string]: string };
        showRemoved: boolean;
        statusFilter: string;
    } | null = null;

    private issuesFilterUiSnapshot: {
        issuesFilters: { [key: string]: string };
        showIssuesRemoved: boolean;
        statusIssuesFilter: string;
    } | null = null;

    constructor(
        public iconSet: IconSetService,
        private cloudSubscriptionService: CloudSubscriptionService,
        private authService: AuthService,
        private router: Router,
        private route: ActivatedRoute,
        private datePipe: DatePipe,
        private cdr: ChangeDetectorRef,
        private teamService: TeamService,
        private assetStatsService: AssetStatsService,
        private repositoryListService: RepositoryListService
    ) {
        iconSet.icons = {...brandSet, ...freeSet};
        this.applyFilters();
    }

    ngAfterViewInit() {
    }

    ngOnInit(): void {
        // @ts-ignore
        this.userRole = localStorage.getItem('userRole');
        this.cdr.detectChanges();

        this.route.paramMap.subscribe((params) => {
            this.id = params.get('id') || '';
        });
        this.route.queryParamMap.subscribe(params => {
            const raw = params.get('finding');
            this.applyFindingParam(raw ? +raw : null);
        });
        this.authService.hc().subscribe({
            next: () => {
            },
            error: () => {
                this.router.navigate(['/login']);
            },
        });
        this.loadCloudSubscriptionInfo();
        this.loadCloudSubscriptionFindingStats();
        this.options2 = {
            responsive: true,
            maintainAspectRatio: false,
            scales: {
                x: {
                    grid: {
                        color: 'rgba(0, 0, 0, 0.05)'
                    }
                },
                y: {
                    beginAtZero: true,
                    grid: {
                        color: 'rgba(0, 0, 0, 0.05)'
                    }
                }
            },
            plugins: {
                legend: {
                    position: 'top',
                    labels: {
                        boxWidth: 12,
                        usePointStyle: true,
                        pointStyle: 'circle'
                    }
                },
                tooltip: {
                    backgroundColor: 'rgba(0, 0, 0, 0.7)',
                    padding: 10,
                    bodyFont: {
                        size: 12
                    },
                    titleFont: {
                        size: 13,
                        weight: 'bold'
                    }
                }
            }
        };
    }

    loadCloudSubscriptionInfo() {
        this.cloudScanInfosLoading = true;
        this.cloudSubscriptionService.getCloudSubscription(+this.id).subscribe({
            next: (response) => {
                this.cloudSubscriptionData = response;
                this.cloudScanInfos = response.cloudScanInfos;
                this.cloudScanInfosLoading = false;
                if (
                    response.scanStatus === 'RUNNING'
                ) {
                    this.scanRunning = true;
                }
            },
            error: () => {
                this.cloudScanInfosLoading = false;
            },
        });
    }

    findingsLoaded = false;
    issuesLoaded = false;

    loadCloudFindings() {
        this.vulnerabilitiesLoading = true;
        this.cloudSubscriptionService.getFindings(+this.id).subscribe({
            next: (response) => {
                this.vulns = response;
                this.filteredVulns = [...this.vulns];
                this.findingsCounts = this.countFindings(this.vulns);
                this.findingsLoaded = true;
                this.tryUpdateSummaryCounts();
                this.applyFilters();
                this.vulnerabilitiesLoading = false;
            },
            error: () => {
                this.vulnerabilitiesLoading = false;
            },
        });
    }

    loadCloudIssues() {
        this.issuesLoading = true;
        this.cloudSubscriptionService.getIssues(+this.id).subscribe({
            next: (response) => {
                this.issues = response;
                this.filteredIssues = [...this.issues];
                this.issuesCounts = this.countFindings(this.issues);
                this.issuesLoaded = true;
                this.tryUpdateSummaryCounts();
                this.applyIssuesFilters();
                this.issuesLoading = false;
            },
            error: () => {
                this.issuesLoading = false;
            },
        });
    }

    tryUpdateSummaryCounts() {
        if (this.findingsLoaded && this.issuesLoaded) {
            this.updateSummaryCounts();
        }
    }

    updateSummaryCounts() {
        const findings = this.findingsCounts || {};
        const issues = this.issuesCounts || {};

        this.counts = {
            critical: (findings.critical || 0) + (issues.critical || 0),
            high: (findings.high || 0) + (issues.high || 0),
            rest: (findings.rest || 0) + (issues.rest || 0)
        };

        this.updateFindingsIssuesChartData();

        this.findingsLoaded = false;
        this.issuesLoaded = false;
    }

    get findingsTotal(): number {
        return (Object.values(this.findingsCounts) as number[]).reduce((a, b) => a + b, 0);
    }

    get issuesTotal(): number {
        return (Object.values(this.issuesCounts) as number[]).reduce((a, b) => a + b, 0);
    }

    get total(): number {
        return this.findingsTotal + this.issuesTotal;
    }

    get findingsPercentage(): number {
        return this.total === 0 ? 0 : Math.round((this.findingsTotal / this.total) * 100);
    }

    get issuesPercentage(): number {
        return this.total === 0 ? 0 : Math.round((this.issuesTotal / this.total) * 100);
    }

    public findingsIssuesChartData: ChartData<'pie', number[], string> = {
        labels: ['Findings', 'Issues'],
        datasets: [
            {
                data: [this.findingsPercentage, this.issuesPercentage],
                backgroundColor: ['#36A2EB', '#FF6384'],
            }
        ]
    };

    public findingsIssuesChartOptions: ChartOptions<'pie'> = {
        responsive: true,
        plugins: {
            legend: {
                position: 'top',
            },
            tooltip: {
                callbacks: {
                    label: (context) => {
                        const label = context.label || '';
                        const value = context.parsed || 0;
                        return `${label}: ${value}%`;
                    }
                }
            }
        }
    };

    updateFindingsIssuesChartData() {
        this.findingsIssuesChartData = {
            labels: ['Findings', 'Issues'],
            datasets: [
                {
                    data: [this.findingsPercentage, this.issuesPercentage],
                    backgroundColor: ['#36A2EB', '#FF6384'],
                }
            ]
        };
        this.cdr.detectChanges();
    }

    loadCloudSubscriptionFindingStats() {
        this.assetStatsService.load({ subscriptionIds: [+this.id] }, ['CLOUD']).subscribe({
            next: (stats) => {
                this.assetStats = stats;
                this.prepareChartData();
            },
        });
    }

    prepareChartData() {
        const days = this.assetStats?.days ?? [];
        const labels = days.map((day) => this.datePipe.transform(day, 'dd MMM'));
        const cloudScanData = days.map((_, index) => Object.values(this.assetStats?.bySource ?? {})
            .reduce((sum, values) => sum + (values[index] ?? 0), 0));
        this.chartLineData = {
            labels: labels,
            datasets: [
                {
                    label: 'Cloud Scan',
                    backgroundColor: 'rgba(220, 220, 220, 0.2)',
                    borderColor: 'rgba(220, 220, 220, 1)',
                    pointBackgroundColor: 'rgba(220, 220, 220, 1)',
                    pointBorderColor: '#fff',
                    data: cloudScanData,
                }
            ],
        };
        this.cdr.detectChanges();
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

    countFindings(vulnerabilities: Vulnerability[]) {
        const counts = {
            critical: 0,
            high: 0,
            rest: 0,
        };

        vulnerabilities.forEach((vuln) => {
            if (vuln.status === 'EXISTING' || vuln.status === 'NEW') {
                if (vuln.severity === 'CRITICAL') {
                    counts.critical++;
                } else if (vuln.severity === 'HIGH') {
                    counts.high++;
                } else {
                    counts.rest++;
                }
            }
        });

        return counts;
    }

    updateFilterName(event: any) {
        const val = event.target.value.toLowerCase();
        this.filters['name'] = val;
        this.applyFilters();
    }

    updateIssuesFilterName(event: any) {
        const val = event.target.value.toLowerCase();
        this.issuesFilters['name'] = val;
        this.applyIssuesFilters();
    }

    updateFilterLocation(event: any) {
        const val = event.target.value.toLowerCase();
        this.filters['location'] = val;
        this.applyFilters();
    }

    updateIssuesFilterLocation(event: any) {
        const val = event.target.value.toLowerCase();
        this.issuesFilters['location'] = val;
        this.applyIssuesFilters();
    }

    updateFilterStatus(event: any) {
        const val = event.target.value;
        this.filters['status'] = val;
        this.statusFilter = val;

        if (val === 'REMOVED') {
            if (!this.showRemoved) this.showRemoved = true;
        } else if (val === 'SUPRESSED') {
        } else if (val === 'NEW' || val === 'EXISTING' || val === '') {
            if (this.showRemoved) this.showRemoved = false;
        }


        this.applyFilters();
    }

    updateIssuesFilterStatus(event: any) {
        const val = event.target.value;
        this.issuesFilters['status'] = val;
        this.statusIssuesFilter = val;

        if (val === 'REMOVED') {
            if (!this.showIssuesRemoved) this.showIssuesRemoved = true;
        } else if (val === 'SUPRESSED') {
        } else if (val === 'NEW' || val === 'EXISTING' || val === '') {
            if (this.showIssuesRemoved) this.showIssuesRemoved = false;
        }

        this.applyIssuesFilters();
    }

    updateFilterSeverity(event: any) {
        const val = event.target.value;
        this.filters['severity'] = val;
        this.applyFilters();
    }

    updateIssuesFilterSeverity(event: any) {
        const val = event.target.value;
        this.issuesFilters['severity'] = val;
        this.applyIssuesFilters();
    }


    toggleShowRemoved(event: any) {
        this.showRemoved = event.target.checked;
        this.applyFilters();
    }

    toggleShowIssuesRemoved(event: any) {
        this.showIssuesRemoved = event.target.checked;
        this.applyIssuesFilters();
    }

    applyFilters() {
        this.filteredVulns = this.vulns.filter((vuln) => {
            const matchesFilters = Object.keys(this.filters).every((key) => {
                const filterValue = this.filters[key];
                if (!filterValue) return true;
                const vulnValue = (vuln as any)[key];
                return vulnValue
                    .toString()
                    .toLowerCase()
                    .includes(filterValue.toLowerCase());
            });

            const matchesStatus = (this.showRemoved || vuln.status !== 'REMOVED');

            return matchesFilters && matchesStatus;
        });
    }

    applyIssuesFilters() {
        this.filteredIssues = this.issues.filter((issue) => {
            const matchesIssuesFilters = Object.keys(this.issuesFilters).every((key) => {
                const filterIssueValue = this.issuesFilters[key];
                if (!filterIssueValue) return true;
                const issueValue = (issue as any)[key];
                return issueValue
                    .toString()
                    .toLowerCase()
                    .includes(filterIssueValue.toLowerCase());
            });

            const matchesIssuesStatus = (this.showIssuesRemoved || issue.status !== 'REMOVED');

            return matchesIssuesFilters && matchesIssuesStatus;

        });
    }

    clearVulnFilters(): void {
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
        this.statusFilter = '';
        this.applyFilters();
    }

    clearIssuesFilters(): void {
        this.issuesFilters = {
            actions: '',
            name: '',
            location: '',
            source: '',
            status: '',
            severity: '',
            dates: '',
        };
        this.showIssuesRemoved = false;
        this.statusIssuesFilter = '';
        this.applyIssuesFilters();
    }

    runScan() {
        this.scanRunning = true;
        this.cdr.detectChanges();
        this.cloudSubscriptionService.runScan(+this.id).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = 'Successfully requested a scan';
                this.toggleToast();
                this.scanRunning = false;
                this.loadCloudFindings();
                this.loadCloudIssues();
                this.cdr.detectChanges();
            },
            error: (error) => {
                this.scanRunning = false;
                this.toastStatus = 'danger';
                this.toastMessage = 'Error starting scan';
                this.toggleToast();
            }
        });
    }

    openChangeTeamModal() {
        // Load available teams first
        this.teamService.get().subscribe({
            next: (teams: Team[]) => {
                this.availableTeams = teams.filter(team => team.id !== this.cloudSubscriptionData?.team?.id);
                this.changeTeamModalVisible = true;
            },
            error: (error: any) => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Error loading teams';
                this.toggleToast();
            }
        });
    }

    executeTeamChange() {
        if (this.confirmationText === 'accept' && this.selectedNewTeamId) {
            this.cloudSubscriptionService.changeTeam(this.cloudSubscriptionData.id, this.selectedNewTeamId).subscribe({
                next: () => {
                    this.toastStatus = 'success';
                    this.toastMessage = 'Team changed successfully';
                    this.toggleToast();
                    this.loadCloudSubscriptionInfo();
                },
                error: (error: any) => {
                    this.toastStatus = 'danger';
                    this.toastMessage = error.error?.message || 'Error changing team';
                    this.toggleToast();
                },
                complete: () => {
                    this.confirmationModalVisible = false;
                    this.confirmationText = '';
                    this.selectedNewTeamId = null;
                }
            });
        }
    }

    closeChangeTeamModal() {
        this.changeTeamModalVisible = false;
        this.selectedNewTeamId = null;
    }

    confirmTeamChange() {
        this.changeTeamModalVisible = false;
        this.confirmationModalVisible = true;
    }

    closeConfirmationModal() {
        this.confirmationModalVisible = false;
        this.confirmationText = '';
    }

    addComment() {
        if (!this.newComment?.trim() || this.isAddingComment || this.selectedRowId === null) {
            return;
        }
        const findingId = this.selectedRowId;
        this.isAddingComment = true;
        this.cloudSubscriptionService.addComment(+this.id, findingId, this.newComment.trim()).subscribe({
            next: () => {
                this.newComment = '';
                this.loadFindingDetails(findingId);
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

    position = 'top-end';
    visible = false;
    percentage = 0;
    toastMessage: string = '';
    toastStatus: string = '';

    toggleToast() {
        this.visible = !this.visible;
    }

    viewVulnerabilityDetails(row: Vulnerability) {
        this.filterUiSnapshot = {
            filters: { ...this.filters },
            showRemoved: this.showRemoved,
            statusFilter: this.statusFilter,
        };
        this.selectedRowId = row.id;
        this.detailsModal = true;
        this.cloudSubscriptionService.getFinding(+this.id, this.selectedRowId).subscribe({
            next: (response) => {
                this.singleVuln = response;
                this.cdr.markForCheck();
            },
        });
    }

    viewIssueDetails(row: Vulnerability) {
        this.issuesFilterUiSnapshot = {
            issuesFilters: { ...this.issuesFilters },
            showIssuesRemoved: this.showIssuesRemoved,
            statusIssuesFilter: this.statusIssuesFilter,
        };
        this.selectedRowId = row.id;
        this.detailsModal = true;
        this.cloudSubscriptionService.getFinding(+this.id, this.selectedRowId).subscribe({
            next: (response) => {
                this.singleVuln = response;
                this.cdr.markForCheck();
            },
        });
    }

    onVisibleChange($event: boolean) {
        this.visible = $event;
        this.percentage = !this.visible ? 0 : this.percentage;
    }

    get lastScanIso(): string | null {
        const dates = (this.cloudScanInfos || []).map((scan: { insertedDate?: string }) => scan.insertedDate).filter(Boolean) as string[];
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
        this.loadFindingDetails(findingId);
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
        this.loadFindingDetails(findingId);
    }

    private loadFindingDetails(findingId: number): void {
        this.findingLoad?.unsubscribe();
        this.findingLoad = this.repositoryListService.cloudFinding(+this.id, findingId).subscribe({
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
        this.loadCloudSubscriptionFindingStats();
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

    /**
     * Handle refresh data with visual feedback
     */
    refreshData(): void {
        // Show loading feedback
        this.toastStatus = 'info';
        this.toastMessage = 'Refreshing statistics data...';
        this.toggleToast();

        // Reload relevant data
        this.loadCloudSubscriptionFindingStats();
    }
}