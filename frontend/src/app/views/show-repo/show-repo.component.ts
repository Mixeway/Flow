import { AssetStats, AssetStatsService } from '../../service/AssetStatsService';
import {
    AfterViewInit,
    ChangeDetectorRef,
    Component,
    OnDestroy,
    OnInit,
    QueryList,
    ViewChildren,
    ViewEncapsulation,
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
    TooltipDirective,
} from '@coreui/angular';
import { IconComponent, IconDirective, IconSetService } from '@coreui/icons-angular';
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
import { ChartjsComponent } from '@coreui/angular-chartjs';
import { ChartData } from 'chart.js/dist/types';
import { RepositoryListService } from '../../service/RepositoryListService';
import { RepositoryRow } from '../../model/repository-list.models';
import { FindingDetails, FindingGroup } from '../../model/repository-findings.models';
import { Subscription } from 'rxjs';
import { ChartOptions } from 'chart.js';
import { DatatableComponent, NgxDatatableModule } from '@swimlane/ngx-datatable';
import {DatePipe, JsonPipe, NgForOf, NgIf} from '@angular/common';
import { RepoService, SastLlmProgressView } from '../../service/RepoService';
import { AuthService } from '../../service/AuthService';
import { ActivatedRoute, Router } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { TeamService } from "../../service/TeamService";
import { JiraService } from "../../service/JiraService";
import {RepositoryFocus, RepositoryInfoComponent} from "./repository-info/repository-info.component";
import {RepositoryFindingsComponent} from "./repository-findings/repository-findings.component";
import {VulnerabilityDetailsComponent} from "./vulnerability-details/vulnerability-details.component";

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

export interface CodeRepoFindingStats {
    id: number;
    dateInserted: string; // Using string to represent ISO date format
    sastCritical: number;
    sastHigh: number;
    sastMedium: number;
    sastRest: number;
    dastCritical: number;
    dastHigh: number;
    dastMedium: number;
    dastRest: number;
    scaCritical: number;
    scaHigh: number;
    scaMedium: number;
    scaRest: number;
    iacCritical: number;
    iacHigh: number;
    iacMedium: number;
    iacRest: number;
    secretsCritical: number;
    secretsHigh: number;
    secretsMedium: number;
    secretsRest: number;
    gitlabCritical: number;
    gitlabHigh: number;
    gitlabMedium: number;
    gitlabRest: number;
    openedFindings: number;
    removedFindings: number;
    reviewedFindings: number;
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
    selector: 'app-show-repo',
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
        RepositoryInfoComponent,
        RepositoryFindingsComponent,
        VulnerabilityDetailsComponent,
        JsonPipe,
    ],
    templateUrl: './show-repo.component.html',
    styleUrls: ['./show-repo.component.scss'],
    providers: [DatePipe, provideMarkdown()],
    encapsulation: ViewEncapsulation.None
})
export class ShowRepoComponent implements OnInit, AfterViewInit, OnDestroy {
    repoData: any;
    repoId: string = '';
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
    topLanguages: { name: string; value: number; color: string }[] = [];
    /** The finding open in the details panel. */
    findingDetails: FindingDetails | null = null;
    private findingLoad?: Subscription;
    suppressReason: string = '';
    suppressReasons: string[] = ['WONT_FIX', 'FALSE_POSITIVE', 'ACCEPTED'];
    grouppedDataTypes: any;
    isAccordionVisible: boolean[] = [];
    /** Backlog of the last 30 days and headline numbers, from the statistics API. */
    assetStats: AssetStats | null = null;
    filtersNew: { [key: string]: string } = {
        group: '',
        name: '',
        version: '',
    };
    scanRunning: boolean = false;
    llmProgress: SastLlmProgressView | null = null;
    private llmProgressTimer: ReturnType<typeof setInterval> | null = null;
    private llmWasActive = false;
    userRole: string = 'USER';

    filteredComponents: any[] = [];
    scanInfos: any[] = [];
    scanInfosFiltered: any[] = [];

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
                label: 'DAST',
                backgroundColor: 'rgba(255, 159, 64, 0.2)', // Example color, adjust as needed
                borderColor: 'rgb(255, 159, 64)',
                pointBackgroundColor: 'rgb(255, 159, 64)',
                pointBorderColor: '#fff',
                data: [],
            },
        ],
    };

    detailsModal: boolean = false;
    selectedRowId: number | null = null;

    /** Rows in display order plus the open one, so the panel can walk prev/next. */
    findingGroups: FindingGroup[] = [];
    selectedGroupIndex: number = -1;
    selectedGroup: FindingGroup | null = null;

    /** The repository as the dashboard lists it, for the numbers under the header. */
    summary: RepositoryRow | null = null;
    /** Bumped when findings changed, so the list loads them again. */
    findingsVersion: number = 0;

    scanInfoLoading: boolean = false;
    scanInfoLimit: number = 20;

    componentsLimit: number = 10;

    // Search filter for Scan Info
    scanInfoFilter: string = '';

    // New properties for team change functionality
    changeTeamModalVisible: boolean = false;
    confirmationModalVisible: boolean = false;
    confirmationText: string = '';
    availableTeams: Team[] = [];
    selectedNewTeamId: number | null = null;

    // Delete repo confirmation modal
    deleteRepoConfirmationVisible: boolean = false;
    deleteConfirmationText: string = '';

    // Comment properties
    newComment: string = '';
    isAddingComment: boolean = false;

    // Selected branch
    selectedBranch: string | null = null;
    selectedBranchId: number | null = null;

    // Branch name from the address (?branch=...); the default branch when absent
    private branchParam: string | null = null;

    jiraEnabled: boolean = false;
    teamId: number | null = null;

    @ViewChildren(DatatableComponent) datatables?: QueryList<DatatableComponent>;

    constructor(
        public iconSet: IconSetService,
        private repoService: RepoService,
        private authService: AuthService,
        private router: Router,
        private route: ActivatedRoute,
        private cdr: ChangeDetectorRef,
        private datePipe: DatePipe,
        private teamService: TeamService,
        private jiraService: JiraService,
        private assetStatsService: AssetStatsService,
        private repositoryListService: RepositoryListService
    ) {
        iconSet.icons = { ...brandSet, ...freeSet };

    }

    ngOnDestroy(): void {
        if (this.llmProgressTimer != null) {
            clearInterval(this.llmProgressTimer);
            this.llmProgressTimer = null;
        }
    }

    ngAfterViewInit() {
        //this.cdr.detectChanges();
    }

    /**
     * ngx-datatable measures its container on init. Tables inside an inactive tab panel
     * measure zero and render collapsed columns, so re-measure once the panel is shown.
     * The panel fades in over 150ms, so measure again after that to catch the final width.
     */
    onRepoTabChange(): void {
        this.recalculateDatatables();
        setTimeout(() => this.recalculateDatatables(), 250);
    }

    private recalculateDatatables(): void {
        this.datatables?.forEach((table) => table.recalculate());
        this.cdr.detectChanges();
    }

    ngOnInit(): void {
        // @ts-ignore
        this.userRole = localStorage.getItem('userRole');
        this.cdr.detectChanges();

        this.route.paramMap.subscribe((params) => {
            this.repoId = params.get('id') || '';
        });
        // The branch and the open finding live in the address, so a link opens the same view and Back closes the panel.
        this.route.queryParamMap.subscribe((params) => {
            this.branchParam = params.get('branch');
            this.applyBranchParam();
            const finding = params.get('finding');
            this.applyFindingParam(finding && /^\d+$/.test(finding) ? +finding : null);
        });
        this.authService.hc().subscribe({
            next: () => {
                // Health check passed, proceed with loading the dashboard
            },
            error: () => {
                this.router.navigate(['/login']);
            },
        });
        this.loadRepoInfo();
        this.pollSastLlmProgress();
        this.llmProgressTimer = setInterval(() => this.pollSastLlmProgress(), 2000);
        this.loadSummary();
        this.loadFindingStats();

        // Enhanced chart options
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

    private pollSastLlmProgress(): void {
        if (!this.repoId) {
            return;
        }
        this.repoService.getSastLlmProgress(+this.repoId).subscribe({
            next: (response) => {
                const active = !!response?.active;
                this.llmProgress = active
                    ? { phase: response.phase, analyzed: response.analyzed, total: response.total }
                    : null;
                // When the AI analysis transitions from running to finished, reload the findings
                // and stats so updated verdicts/statuses appear without a manual page reload.
                if (this.llmWasActive && !active) {
                    this.loadFindings();
                    this.loadFindingStats();
                    this.loadSourceStats();
                }
                this.llmWasActive = active;
            },
            error: () => {
                // Keep the last counter. A single failed poll should not hide the bar.
            },
        });
    }

    loadRepoInfo() {
        this.scanInfoLoading = true;
        this.repoService.getRepo(+this.repoId).subscribe({
            next: (response) => {
                this.repoData = response;
                this.grouppedDataTypes = this.groupAppDataTypesByCategory(
                    this.repoData.appDataTypes
                );
                this.topLanguages = this.getTopLanguages(this.repoData.languages);
                this.filteredComponents = [...this.repoData?.components];
                this.scanInfos = response.scanInfos;
                this.applyScanInfoFilter();
                this.scanInfoLoading = false;
                this.checkJiraConfig(response);
                if (
                    response.sastScan === 'RUNNING' ||
                    response.scaScan === 'RUNNING' ||
                    response.secretsScan === 'RUNNING' ||
                    response.iacScan === 'RUNNING' ||
                    response.dastScan === 'RUNNING'
                ) {
                    this.scanRunning = true;
                }
                this.applyBranchParam();
            },
            error: () => {
                this.scanInfoLoading = false;
            },
        });
    }

    /** The repository's row of the dashboard list: the numbers under the header. */
    loadSummary() {
        this.repositoryListService.list({
            teamIds: [], ids: [+this.repoId], criticalities: [], search: '', attention: [],
            sort: 'RISK', ascending: false, page: 0, size: 1,
        }).subscribe({
            next: (page) => this.summary = page.items[0] ?? null,
            error: () => this.summary = null,
        });
    }

    loadFindingStats() {
        this.assetStatsService.load({ repoIds: [+this.repoId] }).subscribe({
            next: (stats) => {
                this.assetStats = stats;
                this.prepareChartData();
            },
        });
    }

    /** Findings changed: the list and the numbers load again. */
    refreshFindings() {
        this.findingsVersion++;
        this.loadSummary();
    }

    /** A number under the header was clicked: the list shows those findings of the default branch. */
    onFocus(focus: RepositoryFocus) {
        this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { quick: focus === 'open' ? null : focus, status: null, severity: null, q: null, source: null, branch: null },
            queryParamsHandling: 'merge',
            replaceUrl: true,
        });
        document.querySelector('app-repository-findings')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }

    /**
     * Opens the panel for a grouped row. The group list is kept so the panel's prev/next
     * arrows walk the rows in the order the table is currently showing them.
     */
    onViewFindingGroup(event: { group: FindingGroup; groups: FindingGroup[]; index: number }) {
        this.findingGroups = event.groups;
        this.selectedGroupIndex = event.index;
        this.openGroupAt(event.index >= 0 ? event.index : 0, event.group);
    }

    /** Called by the panel's prev/next arrows. */
    onNavigateGroup(offset: number) {
        const target = this.selectedGroupIndex + offset;
        if (target < 0 || target >= this.findingGroups.length) {
            return;
        }
        this.openGroupAt(target);
    }

    private openGroupAt(index: number, fallbackGroup?: FindingGroup) {
        const group = this.findingGroups[index] ?? fallbackGroup;
        if (!group) {
            return;
        }
        const wasOpen = this.detailsModal;
        this.selectedGroupIndex = index;
        this.selectedGroup = group;
        this.showFinding(group.representative.id, !wasOpen);
    }

    /** Shows a specific instance of the open group without leaving the panel. */
    onSelectGroupInstance(instanceId: number) {
        this.showFinding(instanceId, false);
    }

    /** The same finding on another branch: list that branch and show it there. */
    onOpenBranchFinding(event: { findingId: number; branchName: string; isDefault: boolean }) {
        this.selectedGroup = null;
        this.selectedGroupIndex = -1;
        this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { branch: event.isDefault ? null : event.branchName, finding: event.findingId },
            queryParamsHandling: 'merge',
            replaceUrl: true,
        });
    }

    /**
     * Opens a finding by naming it in the address. Opening the panel adds a history entry, so Back closes it;
     * moving within the open panel replaces the entry.
     */
    private showFinding(findingId: number, addHistory: boolean) {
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

    /** Follows the address: a link or Back naming a finding opens it, one naming none closes the panel. */
    private applyFindingParam(findingId: number | null) {
        if (findingId === null) {
            this.detailsModal = false;
            return;
        }
        if (findingId === this.selectedRowId && this.detailsModal) {
            return;
        }
        const index = this.findingGroups.findIndex((group) => group.ids.includes(findingId));
        this.selectedGroupIndex = index;
        this.selectedGroup = index >= 0 ? this.findingGroups[index] : null;
        this.selectedRowId = findingId;
        this.detailsModal = true;
        this.loadFinding(findingId);
    }

    private loadFinding(findingId: number) {
        this.findingLoad?.unsubscribe();
        this.findingLoad = this.repositoryListService.finding(+this.repoId, findingId).subscribe({
            next: (details) => this.findingDetails = details,
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'This finding could not be loaded. It may belong to another repository.';
                this.visible = true;
                this.closeModal();
            },
        });
    }

    /** The panel closed itself (Esc, backdrop). It also reports closed when it starts, which is no reason to act. */
    handleDetailsModal(visible: boolean) {
        if (!visible && this.detailsModal) {
            this.closeModal();
        }
    }

    closeModal() {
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

    getTopLanguages(languages: { [name: string]: number }): {
        name: string;
        value: number;
        color: string;
    }[] {
        const colors = ['success', 'warning', 'primary', 'secondary', 'info'];

        return Object.entries(languages)
            .map(([name, value], index) => ({ name, value, color: colors[index] }))
            .sort((a, b) => b.value - a.value) // Sort by value descending
            .slice(0, 4); // Take the top 4 entries
    }

    position = 'top-end';
    visible = false;
    percentage = 0;
    toastMessage: string = '';
    toastStatus: string = '';

    toggleToast() {
        this.visible = !this.visible;
    }
    onVisibleChange($event: boolean) {
        this.visible = $event;
        this.percentage = !this.visible ? 0 : this.percentage;
    }

    reactivateFinding() {
        if (this.selectedRowId) {
            this.repoService
                .reActivateFinding(+this.repoId, this.selectedRowId)
                .subscribe({
                    next: (response) => {
                        this.toastStatus = 'success';
                        this.toastMessage = 'Successfully Re-Activated finding';
                        this.toggleToast();
                        this.refreshFindings();
                    },
                });
        }
        this.closeModal();
    }

    /** Lists another branch by putting it in the address, so the view can be shared. */
    onBranchSelect(branchId: number) {
        const branch = this.getVisibleRepoBranches().find((b: any) => b && String(b.id) === String(branchId));
        if (!branch) {
            return;
        }
        const isDefault = String(branch.id) === String(this.repoData?.defaultBranch?.id);
        this.router.navigate([], {
            relativeTo: this.route,
            queryParams: { branch: isDefault ? null : branch.name },
            queryParamsHandling: 'merge',
            replaceUrl: true,
        });
    }

    /** Shows the branch the address names, or the default branch when it names none or an unknown one. */
    private applyBranchParam(): void {
        if (!this.repoData) {
            return;
        }
        const named = this.branchParam
            ? this.getVisibleRepoBranches().find((b: any) => b.name === this.branchParam)
            : null;
        const isDefault = !named || String(named.id) === String(this.repoData?.defaultBranch?.id);
        const branchId = isDefault ? null : +named.id;
        if (branchId !== this.selectedBranchId) {
            // The rows the panel walks belong to the branch listed before.
            this.findingGroups = [];
        }
        this.selectedBranch = isDefault ? null : named.name;
        this.selectedBranchId = branchId;
    }

    private getVisibleRepoBranches(): any[] {
        const branches = this.repoData?.branches || [];
        const visibleBranches = branches.filter((branch: any) =>
            !!branch && branch.existsOnRemote === true
        );
        if (this.repoData?.defaultBranch) {
            return [this.repoData.defaultBranch, ...visibleBranches];
        }
        return visibleBranches;
    }

    groupAppDataTypesByCategory(appDataTypes: AppDataType[]): GroupedAppDataType[] {
        const categoryGroupMap: { [key: string]: AppDataType[] } = {};

        appDataTypes.forEach((appDataType) => {
            appDataType.categoryGroups.forEach((categoryGroup) => {
                if (!categoryGroupMap[categoryGroup]) {
                    categoryGroupMap[categoryGroup] = [];
                }

                // Check if appDataType already exists in the category group based on a unique property
                const isDuplicate = categoryGroupMap[categoryGroup].some(
                    (existingAppDataType) =>
                        existingAppDataType.id === appDataType.id ||
                        existingAppDataType.name === appDataType.name
                );

                if (!isDuplicate) {
                    categoryGroupMap[categoryGroup].push(appDataType);
                }
            });
        });

        return Object.keys(categoryGroupMap).map((categoryGroup) => ({
            categoryGroup,
            appDataTypes: categoryGroupMap[categoryGroup],
        }));
    }

    toggleAccordion(index: number): void {
        this.isAccordionVisible[index] = !this.isAccordionVisible[index];
    }

    getKeys(obj: any): string[] {
        return Object.keys(obj);
    }
    prepareChartData() {
        const days = this.assetStats?.days ?? [];
        const labels = days.map((day) => this.datePipe.transform(day, 'dd MMM'));
        const openOf = (source: string) => this.assetStats?.bySource[source] ?? days.map(() => 0);
        const sastData = openOf('SAST');
        const iacData = openOf('IAC');
        const secretsData = openOf('SECRETS');
        const scaData = openOf('SCA');
        const gitlabData = openOf('GITLAB_SCANNER');

        this.chartLineData = {
            labels: labels,
            datasets: [
                {
                    label: 'SAST',
                    backgroundColor: 'rgba(220, 220, 220, 0.2)',
                    borderColor: 'rgba(220, 220, 220, 1)',
                    pointBackgroundColor: 'rgba(220, 220, 220, 1)',
                    pointBorderColor: '#fff',
                    data: sastData,
                },
                {
                    label: 'IaC',
                    backgroundColor: 'rgba(151, 187, 205, 0.2)',
                    borderColor: 'rgb(71, 180, 234)',
                    pointBackgroundColor: 'rgb(71, 163, 211)',
                    pointBorderColor: '#bd7777',
                    data: iacData,
                },
                {
                    label: 'Secrets',
                    backgroundColor: 'rgba(151, 187, 205, 0.2)',
                    borderColor: 'rgb(28, 197, 45)',
                    pointBackgroundColor: 'rgb(102, 190, 107)',
                    pointBorderColor: '#bd7777',
                    data: secretsData,
                },
                {
                    label: 'SCA',
                    backgroundColor: 'rgba(151, 187, 205, 0.2)',
                    borderColor: 'rgb(210, 124, 56)',
                    pointBackgroundColor: 'rgb(128, 101, 56)',
                    pointBorderColor: '#bd7777',
                    data: scaData,
                },
                {
                    label: 'GitLab',
                    backgroundColor: 'rgba(255, 165, 0, 0.2)',
                    borderColor: 'rgb(255, 140, 0)',
                    pointBackgroundColor: 'rgb(255, 165, 0)',
                    pointBorderColor: '#ffa500',
                    data: gitlabData,
                },
            ],
        };
    }
    hasTrendData(): boolean {
        return (this.assetStats?.days.length ?? 0) > 0;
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

    updateFilterGroup(event: any) {
        const val = event.target.value.toLowerCase();
        this.filtersNew['group'] = val;
        this.applyFiltersNew();
    }

    updateFilterNameNew(event: any) {
        const val = event.target.value.toLowerCase();
        this.filtersNew['name'] = val;
        this.applyFiltersNew();
    }

    updateFilterVersion(event: any) {
        const val = event.target.value.toLowerCase();
        this.filtersNew['version'] = val;
        this.applyFiltersNew();
    }

    applyFiltersNew() {
        this.filteredComponents = this.repoData?.components.filter(
            (component: { groupid: string; name: string; version: string }) => {
                return (
                    (!this.filtersNew['group'] ||
                        component.groupid?.toLowerCase().includes(this.filtersNew['group'])) &&
                    (!this.filtersNew['name'] ||
                        component.name?.toLowerCase().includes(this.filtersNew['name'])) &&
                    (!this.filtersNew['version'] ||
                        component.version?.toLowerCase().includes(this.filtersNew['version']))
                );
            }
        );
    }

    runScan() {
        this.repoService.runScan(+this.repoId).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = response?.status === 'queued'
                    ? 'Scan added to the queue. It will start once the scan or AI analysis running for this repository finishes.'
                    : 'Successfully requested a scan';
                this.toggleToast();
                this.loadRepoInfo();
            },
        });
    }

    evaluateWithLlm(source: 'SAST' | 'SECRETS') {
        this.repoService.runLlmEvaluation(+this.repoId, source).subscribe({
            next: (response) => {
                const label = source === 'SECRETS' ? 'secrets' : 'SAST';
                this.toastStatus = 'success';
                this.toastMessage = response?.status === 'queued'
                    ? `AI scan added to the queue. ${label} analysis will start once the scans ahead of it finish.`
                    : `AI verification requested. ${label} analysis will run in the background.`;
                this.toggleToast();
                this.loadRepoInfo();
                if (source === 'SAST') {
                    this.pollSastLlmProgress();
                }
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Failed to start AI verification';
                this.toggleToast();
            }
        });
    }

    runScanForBranch(branchName: string) {
        this.repoService.runScanForBranch(+this.repoId, branchName).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = response?.status === 'queued'
                    ? `Scan for branch ${branchName} added to the queue. It will start once the scan or AI analysis running for this repository finishes.`
                    : `Scan requested for branch: ${branchName}`;
                this.toggleToast();
                this.loadRepoInfo();
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Failed to start scan for selected branch';
                this.toggleToast();
            }
        });
    }

    uploadSbomScan(payload: { file: File; branch?: string }) {
        this.repoService.uploadSbomScan(+this.repoId, payload.file, payload.branch).subscribe({
            next: () => {
                this.toastStatus = 'success';
                this.toastMessage = 'SBOM uploaded; SCA scan has been queued';
                this.toggleToast();
                this.loadRepoInfo();
            },
            error: (err: any) => {
                this.toastStatus = 'danger';
                const status = err?.status;
                const msg = err?.error?.status ?? err?.error?.message ?? err?.message;
                if (status === 429) {
                    this.toastMessage = typeof msg === 'string' ? msg : 'Too many scan requests; try again later';
                } else if (status === 400 && typeof msg === 'string') {
                    this.toastMessage = msg;
                } else {
                    this.toastMessage = 'Failed to upload SBOM or start SCA scan';
                }
                this.toggleToast();
            },
        });
    }

    onAccessTokenChanged(): void {
        this.toastStatus = 'success';
        this.toastMessage = 'Access token tested and saved';
        this.visible = true;
    }

    openDeleteRepoModal(): void {
        this.deleteConfirmationText = '';
        this.deleteRepoConfirmationVisible = true;
    }

    closeDeleteRepoModal(): void {
        this.deleteRepoConfirmationVisible = false;
        this.deleteConfirmationText = '';
    }

    executeDeleteRepo(): void {
        const repoId = this.repoData?.id || (this.repoId ? +this.repoId : null);
        if (!repoId || this.deleteConfirmationText !== 'accept') {
            return;
        }
        this.repoService.deleteRepo(repoId).subscribe({
            next: () => {
                this.toastStatus = 'success';
                this.toastMessage = 'Repository deleted successfully';
                this.toggleToast();
                this.closeDeleteRepoModal();
                this.router.navigate(['/dashboard']);
            },
            error: (error: any) => {
                this.toastStatus = 'danger';
                this.toastMessage = error?.error?.message || 'Error deleting repository';
                this.toggleToast();
            }
        });
    }

    /** Suppresses the findings chosen in the list as false positives, on every branch. */
    suppressSelectedFindings(findingIds: number[]) {
        if (!findingIds.length) {
            return;
        }
        this.repoService.suppressMultipleFindings(+this.repoId, findingIds).subscribe({
            next: () => {
                this.toastStatus = 'success';
                this.toastMessage = `Suppressed ${findingIds.length} ${findingIds.length === 1 ? 'finding' : 'findings'}`;
                this.toggleToast();
                this.refreshFindings();
            },
            error: () => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Failed to suppress selected findings';
                this.toggleToast();
            },
        });
    }

    onFindingSuppressed(): void {
        this.toastStatus = 'success';
        this.toastMessage = 'Successfully Suppressed finding';
        this.toggleToast();
        this.refreshFindings();
    }

    // Scan Info Filter Methods
    updateScanInfoFilter(event: any) {
        const val = event.target.value.toLowerCase();
        this.scanInfoFilter = val;
        this.applyScanInfoFilter();
    }

    applyScanInfoFilter() {
        this.scanInfosFiltered = this.scanInfos.filter((scanInfo) => {
            return (
                scanInfo.codeRepoBranch.name.toLowerCase().includes(this.scanInfoFilter) ||
                scanInfo.commitId.toLowerCase().includes(this.scanInfoFilter)
            );
        });
    }

    addComment() {
        if (!this.newComment?.trim() || this.isAddingComment || this.selectedRowId === null) {
            return;
        }

        const findingId = this.selectedRowId; // Store in a const to ensure type safety
        this.isAddingComment = true;

        this.repoService.addComment(+this.repoId, findingId, this.newComment.trim())
            .subscribe({
                next: () => {
                    // Refresh the finding details to get updated comments
                    this.newComment = '';
                    this.loadFinding(findingId);
                },
                error: (error) => {
                    this.toastStatus = 'danger';
                    this.toastMessage = 'Error adding comment';
                    this.toggleToast();
                },
                complete: () => {
                    this.isAddingComment = false;
                }
            });
    }

    openChangeTeamModal() {
        // Load available teams first
        this.teamService.get().subscribe({
            next: (teams: Team[]) => {
                this.availableTeams = teams.filter(team => team.id !== this.repoData?.team?.id);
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
            this.repoService.changeTeam(this.repoData.id, this.selectedNewTeamId).subscribe({
                next: () => {
                    this.toastStatus = 'success';
                    this.toastMessage = 'Team changed successfully';
                    this.toggleToast();
                    this.loadRepoInfo();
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

    /**
     * Clear all filters for components
     */
    clearComponentFilters(): void {
        this.filtersNew = {
            group: '',
            name: '',
            version: '',
        };
        this.applyFiltersNew();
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
        this.loadFindingStats();
        this.loadSummary();
    }

    // ============ JIRA Integration ============

    private checkJiraConfig(repoData: any): void {
        if (repoData?.team?.id) {
            this.teamId = repoData.team.id;
            this.jiraService.getConfiguration(repoData.team.id).subscribe({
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
        if (!this.teamId) return;
        this.jiraService.createTicket(this.teamId, findingId).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = 'JIRA ticket created: ' + (response?.message || '');
                this.visible = true;
                this.refreshFindings();
            },
            error: (error) => {
                this.toastStatus = 'danger';
                this.toastMessage = error?.error?.message || 'Error creating JIRA ticket';
                this.visible = true;
            }
        });
    }

    /**
     * A grouped row is one unit of work, so it gets one ticket describing every finding it
     * covers - not one ticket per CVE or per location.
     */
    createJiraTicketForGroup(findingIds: number[]): void {
        if (!this.teamId || !findingIds?.length) return;
        this.jiraService.createTicketForGroup(this.teamId, findingIds).subscribe({
            next: (response) => {
                this.toastStatus = response.ticketsCreated > 0 ? 'success' : 'danger';
                this.toastMessage = response.message;
                this.visible = true;
                this.refreshFindings();
            },
            error: (error) => {
                this.toastStatus = 'danger';
                this.toastMessage = error?.error?.message || 'Error creating JIRA ticket';
                this.visible = true;
            }
        });
    }

    createJiraTicketsBulk(findingIds: number[]): void {
        if (!this.teamId || findingIds.length === 0) return;
        this.jiraService.createTicketsBulk(this.teamId, findingIds).subscribe({
            next: (response) => {
                this.toastStatus = 'success';
                this.toastMessage = response.message;
                this.visible = true;
                this.refreshFindings();
            },
            error: (error) => {
                this.toastStatus = 'danger';
                this.toastMessage = 'Error creating JIRA tickets';
                this.visible = true;
            }
        });
    }
}