import {
    Component,
    DestroyRef,
    inject,
    OnInit,
    Renderer2,
    ViewChild,
    TemplateRef,
    Output, EventEmitter
} from '@angular/core';
import {FormBuilder, FormControl, FormGroup, ReactiveFormsModule, Validators} from '@angular/forms';
import {NgxDatatableModule} from '@swimlane/ngx-datatable';
import {
    AvatarComponent,
    ButtonDirective,
    ButtonGroupComponent,
    CardBodyComponent,
    CardComponent,
    CardFooterComponent,
    CardHeaderComponent,
    ColComponent,
    FormCheckLabelDirective, FormControlDirective, FormDirective, FormSelectDirective,
    GutterDirective, InputGroupComponent, InputGroupTextDirective, ModalBodyComponent,
    ModalComponent, ModalFooterComponent, ModalHeaderComponent, ModalTitleDirective,
    ProgressBarDirective,
    ProgressComponent,
    RowComponent, RowDirective, SpinnerComponent, TabContentComponent, TabDirective,
    TableDirective, TabPanelComponent, TabsComponent, TabsContentComponent, TabsListComponent,
    TextColorDirective, ToastBodyComponent, ToastComponent, ToasterComponent, ToastHeaderComponent, TooltipDirective
} from '@coreui/angular';
import {IconDirective} from '@coreui/icons-angular';
import {WidgetsBrandComponent} from '../widgets/widgets-brand/widgets-brand.component';
import {DatePipe, DOCUMENT, NgClass, NgForOf, NgIf, NgStyle} from "@angular/common";
import {IconSetService, IconSetModule} from "@coreui/icons-angular";
import {brandSet, cilEnvelopeOpen, flagSet, freeSet} from "@coreui/icons";
import {Router, RouterLink} from "@angular/router";
import {AuthService} from "../../service/AuthService";
import {DashboardService} from "../../service/DashboardService";
import {TeamService} from "../../service/TeamService";
import {CloudService} from "../../service/CloudService";
import {AppConfigService} from "../../service/AppConfigService";
import {RepositoryKpiStripComponent} from "./components/repository-kpi-strip.component";
import {RepositoryListComponent} from "./components/repository-list.component";
import {AddRepositoriesWizardComponent} from "./components/add-repositories-wizard.component";

interface CodeRepo {
    id: number;
    target: string;
    repo_url: string;
    team: string;
    sast: string;
    iac: string;
    secrets: string;
    sca: string;
    dast: string;
    gitlab: string;
}

interface SimpleUser {
    id: number
    username: string
}

interface Team {
    id: number;
    name: string;
    users: SimpleUser[];
    remoteIdentifier: string;
}

interface TeamDto {
    name: string;
}

interface CloudSubscription {
    id: number;
    name: string;
    team: string;
    externalProjectName: string;
    scanStatus: string;
}

@Component({
    templateUrl: 'dashboard.component.html',
    styleUrls: ['dashboard.component.scss'],
    standalone: true,
    imports: [
        CardComponent, CardBodyComponent,
        RowComponent, ColComponent, ButtonDirective, IconDirective, ReactiveFormsModule,
        CardHeaderComponent,
        NgxDatatableModule, ModalComponent, ModalHeaderComponent, ModalBodyComponent,
        ModalFooterComponent, InputGroupComponent, InputGroupTextDirective,
        FormControlDirective, NgIf, FormSelectDirective, FormDirective, RowDirective,
        ModalTitleDirective, SpinnerComponent, TooltipDirective, NgForOf, ToasterComponent,
        ToastComponent, ToastHeaderComponent, ToastBodyComponent, TabDirective, TabsComponent,
        TabsListComponent, TabsContentComponent, TabPanelComponent, NgClass, RouterLink, DatePipe,
        RepositoryKpiStripComponent, RepositoryListComponent, AddRepositoriesWizardComponent
    ]
})
export class DashboardComponent implements OnInit {
    private static readonly SEARCH_DEBOUNCE_MS = 300;

    @ViewChild('actionsTemplate', {static: true}) actionsTemplate!: TemplateRef<any>;
    newTeamForm: FormGroup;
    isLoading = false;
    repoUrl: string = "";
    accessToken: string = "";
    teams: Team[] = [];
    teamsForSelect: Team[] = [];
    private allTeams: Team[] = [];
    private teamsLoaded = false;
    private teamsLoading = false;
    private reposForTeams: CodeRepo[] = [];
    private reposForTeamsLoaded = false;
    private reposForTeamsLoading = false;
    private cloudSubscriptionsLoaded = false;
    private cloudSubscriptionsLoading = false;
    private cloudRowsForTeams: CloudSubscription[] = [];
    private cloudRowsForTeamsLoaded = false;
    private cloudRowsForTeamsLoading = false;
    private repositoryProvidersLoaded = false;
    private repositoryProvidersLoading = false;
    activeTab = 0;
    canManage: boolean = false;
    @Output() userRoleSet: EventEmitter<string> = new EventEmitter<string>();
    appInfo: any;
    role: string | null = "none";
    isAdmin = false;
    isTeamManager = false;
    providerRows: any[] = [];
    providerColumns: any[] = [
        { prop: 'providerType', name: 'Provider' },
        { prop: 'apiUrl', name: 'API URL' },
        { prop: 'defaultTeamName', name: 'Default Team' },
        { prop: 'lastSyncDate', name: 'Last Sync' },
        { prop: 'syncedRepoCount', name: 'Synced Repositories' }
    ];
    selectedRepos: any[] = [];
    /** Changes whenever repositories were added or changed, so the list and its numbers load again. */
    repoListVersion = 0;
    /** How far the add-repositories wizard is while it works hidden, or null. */
    addProgress: string | null = null;
    visibleChangeTeamModal = false;
    changeTeamForm: FormGroup;
    visibleChangeTokenModal = false;
    changeTokenForm: FormGroup;




    cloudRows: CloudSubscription[] = [];
    cloudTotalCount = 0;
    cloudPageSize = 10;
    cloudCurrentPage = 0;
    cloudSearchTerm = '';
    cloudLoading = false;
    cloudColumns: any[] = [];

    teamsColumns: any[] = [];
    teamsTotalCount = 0;
    teamsPageSize = 10;
    teamsCurrentPage = 0;
    teamsSearchTerm = '';
    teamsTableLoading = false;
    providerSearchTerm = '';
    private cloudSearchDebounceTimer?: ReturnType<typeof setTimeout>;
    private teamsSearchDebounceTimer?: ReturnType<typeof setTimeout>;
    private providerSearchDebounceTimer?: ReturnType<typeof setTimeout>;

    readonly #destroyRef: DestroyRef = inject(DestroyRef);
    readonly #document: Document = inject(DOCUMENT);
    readonly #renderer: Renderer2 = inject(Renderer2);


    constructor(
        public iconSet: IconSetService,
        private fb: FormBuilder,
        private router: Router,
        private authService: AuthService,
        private dashboardService: DashboardService,
        private teamService: TeamService,
        private cloudService: CloudService,
        private appInfoService: AppConfigService
    ) {
        // iconSet singleton
        iconSet.icons = {...freeSet, ...iconSet, ...brandSet};
        this.newTeamForm = this.fb.group({
            name: ['', Validators.required],
            remoteIdentifier: ['']
        });
        this.changeTeamForm = this.fb.group({
            newTeamId: ['', Validators.required]
        });
        this.changeTokenForm = this.fb.group({
            accessToken: ['', Validators.required]
        });
        this.#destroyRef.onDestroy(() => {
            if (this.cloudSearchDebounceTimer) {
                clearTimeout(this.cloudSearchDebounceTimer);
            }
            if (this.teamsSearchDebounceTimer) {
                clearTimeout(this.teamsSearchDebounceTimer);
            }
            if (this.providerSearchDebounceTimer) {
                clearTimeout(this.providerSearchDebounceTimer);
            }
        });
    }


    openChangeTeamModal() {
        this.ensureTeamsLoaded();
        this.visibleChangeTeamModal = true;
    }

    handleChangeTeamModalChange(event: boolean) {
        this.visibleChangeTeamModal = event;
    }

    openChangeTokenModal() {
        this.visibleChangeTokenModal = true;
    }

    handleChangeTokenModalChange(event: boolean) {
        this.visibleChangeTokenModal = event;
    }

    onSubmitChangeTeam() {
        if (this.changeTeamForm.invalid) {
            this.showToast('danger', 'Please select a new team.');
            return;
        }
        if (this.selectedRepos.length === 0) {
            this.showToast('danger', 'No repositories selected.');
            return;
        }

        const repoIds = this.selectedRepos.map(repo => repo.id);
        const { newTeamId } = this.changeTeamForm.value;

        this.dashboardService.changeTeamForRepos(repoIds, newTeamId).subscribe({
            next: () => {
                this.showToast('success', 'Teams changed successfully for selected repositories.');
                this.visibleChangeTeamModal = false;
                this.selectedRepos = []; // Clear selection
                this.repoListVersion++;
            },
            error: (err) => {
                this.showToast('danger', `Error changing teams: ${err.error?.message || 'Please try again.'}`);
            }
        });
    }

    onSubmitChangeToken() {
        if (this.changeTokenForm.invalid) {
            this.showToast('danger', 'Please provide a new access token.');
            return;
        }
        if (this.selectedRepos.length === 0) {
            this.showToast('danger', 'No repositories selected.');
            return;
        }

        const repoIds = this.selectedRepos.map(repo => repo.id);
        const accessToken = (this.changeTokenForm.value.accessToken || '').trim();
        if (!accessToken) {
            this.showToast('danger', 'Access token cannot be empty.');
            return;
        }

        this.dashboardService.changeAccessTokenForRepos(repoIds, accessToken).subscribe({
            next: () => {
                this.showToast('success', 'Access token updated for selected repositories.');
                this.visibleChangeTokenModal = false;
                this.selectedRepos = [];
                this.changeTokenForm.reset();
                this.repoListVersion++;
            },
            error: (err) => {
                this.showToast('danger', `Error changing access token: ${err.error?.message || 'Please try again.'}`);
            }
        });
    }


    ngOnInit(): void {
        let userRole = localStorage.getItem('userRole');
        this.role = userRole;
        this.isAdmin = userRole === 'ADMIN';
        this.isTeamManager = userRole === 'TEAM_MANAGER';
        this.authService.hc().subscribe({
            next: (response) => {
                if (!userRole) {
                    localStorage.setItem('userRole', response.status.replace("ROLE_", ""));
                    location.reload();
                }
                this.canManage = true;
            },
            error: () => {
                // Health check failed, redirect to login
                this.router.navigate(['/login']);
            }
        });
        this.initCloudColumns();
        this.initTeamsColumns();
        this.loadAppInfo();
    }

    // Add this new method to fetch data
    loadRepositoryProviders() {
        this.ensureRepositoryProvidersLoaded(true);
    }

    ensureRepositoryProvidersLoaded(forceReload = false) {
        if (!this.isAdmin) {
            return;
        }
        if (this.repositoryProvidersLoading) {
            return;
        }
        if (!this.providerSearchTerm && this.repositoryProvidersLoaded && !forceReload) {
            return;
        }
        this.repositoryProvidersLoading = true;
        this.dashboardService.getRepositoryProviders(this.providerSearchTerm).subscribe({
            next: (data) => {
                this.providerRows = data;
                if (!this.providerSearchTerm) {
                    this.repositoryProvidersLoaded = true;
                }
                this.repositoryProvidersLoading = false;
            },
            error: (err) => {
                console.error('Failed to load repository providers', err);
                this.showToast('danger', 'Could not load repository providers.');
                this.repositoryProvidersLoading = false;
            }
        });
    }

    loadAppInfo(): void {
        this.appInfoService.getAppModeInfo().subscribe({
            next: (data) => {
                this.appInfo = data;
            },
            error: (err) => {
                console.error('Failed to load app info:', err);
            }
        });
    }

    loadCloudSubscriptions(page = 0) {
        this.ensureCloudSubscriptionsLoaded(true, page);
    }

    ensureCloudSubscriptionsLoaded(forceReload = false, page = 0) {
        if (this.cloudSubscriptionsLoading) {
            return;
        }
        if (this.cloudSubscriptionsLoaded && !forceReload) {
            return;
        }
        this.cloudSubscriptionsLoading = true;
        this.cloudLoading = true;
        this.cloudService.getCloudSubscriptionsPaged(page, this.cloudPageSize, this.cloudSearchTerm).subscribe({
            next: (response) => {
                this.cloudRows = response.content ?? [];
                this.cloudTotalCount = response.totalElements ?? this.cloudRows.length;
                this.cloudCurrentPage = response.number ?? page;
                this.cloudTemp = [...this.cloudRows];
                this.cloudSubscriptionsLoaded = true;
                this.cloudSubscriptionsLoading = false;
                this.cloudLoading = false;
                if (this.teamsLoaded && this.reposForTeamsLoaded && this.cloudRowsForTeamsLoaded) {
                    this.rebuildTeamsWithStatuses();
                }
            },
            error: (error) => {
                // Handle error
                console.error('Error loading cloud subscriptions:', error);
                this.cloudSubscriptionsLoading = false;
                this.cloudLoading = false;
            }
        });
    }

    onCloudPage(event: { offset: number }) {
        const requestedPage = event?.offset ?? 0;
        if (requestedPage === this.cloudCurrentPage) {
            return;
        }
        this.loadCloudSubscriptions(requestedPage);
    }

    ensureCloudSubscriptionsForTeamsLoaded(forceReload = false) {
        if (this.cloudRowsForTeamsLoading) {
            return;
        }
        if (this.cloudRowsForTeamsLoaded && !forceReload) {
            return;
        }

        this.cloudRowsForTeamsLoading = true;
        this.cloudService.getCloudSubscriptions().subscribe({
            next: (response) => {
                this.cloudRowsForTeams = response ?? [];
                this.cloudRowsForTeamsLoaded = true;
                this.cloudRowsForTeamsLoading = false;
                if (this.teamsLoaded && this.reposForTeamsLoaded) {
                    this.rebuildTeamsWithStatuses();
                }
            },
            error: (error) => {
                console.error('Error loading full cloud subscriptions for team stats:', error);
                this.cloudRowsForTeamsLoading = false;
            }
        });
    }

    /**
     * Load additional dashboard metrics (teams count, scan counts, etc.)
     */

    loadTeams() {
        this.ensureTeamsLoaded(true);
    }

    ensureTeamsLoaded(forceReload = false) {
        if (this.teamsLoading) {
            return;
        }
        if (this.teamsLoaded && !forceReload) {
            return;
        }
        this.teamsLoading = true;
        this.teamService.get().subscribe({
            next: (response: Team[]) => {
                this.allTeams = response ?? [];
                this.teamsForSelect = [...this.allTeams];
                this.teamsLoaded = true;
                if (this.activeTab === 2 && this.reposForTeamsLoaded && this.cloudRowsForTeamsLoaded) {
                    this.rebuildTeamsWithStatuses();
                }
                this.teamsLoading = false;
            },
            error: (error: any) => {
                console.error('Error loading teams:', error);
                this.teamsLoading = false;
            }
        });
    }

    loadTeamsPage(page = 0) {
        this.teamsTableLoading = true;
        this.teamService.getPaged(page, this.teamsPageSize, this.teamsSearchTerm).subscribe({
            next: (response) => {
                this.teams = response.content ?? [];
                this.teamsTotalCount = response.totalElements ?? this.teams.length;
                this.teamsCurrentPage = response.number ?? page;

                if (this.reposForTeamsLoaded && this.cloudRowsForTeamsLoaded) {
                    this.rebuildTeamsWithStatuses();
                } else {
                    this.teamsTemp = [...this.teams];
                }

                this.teamsTableLoading = false;
            },
            error: (error) => {
                console.error('Error loading paged teams:', error);
                this.teamsTableLoading = false;
            }
        });
    }

    onTeamsPage(event: { offset: number }) {
        const requestedPage = event?.offset ?? 0;
        if (requestedPage === this.teamsCurrentPage) {
            return;
        }
        this.loadTeamsPage(requestedPage);
    }

    ensureReposForTeamsLoaded(forceReload = false) {
        if (this.reposForTeamsLoading) {
            return;
        }
        if (this.reposForTeamsLoaded && !forceReload) {
            return;
        }

        this.reposForTeamsLoading = true;
        this.dashboardService.getRepos().subscribe({
            next: (response) => {
                this.reposForTeams = response ?? [];
                this.reposForTeamsLoaded = true;
                if (this.teamsLoaded) {
                    this.rebuildTeamsWithStatuses();
                }
                this.reposForTeamsLoading = false;
            },
            error: (error) => {
                console.error('Error loading full code repos for team stats:', error);
                this.reposForTeamsLoading = false;
            }
        });
    }

    rebuildTeamsWithStatuses() {
        if (!this.teams.length) {
            return;
        }

        const currentPageTeams = [...this.teams];
        this.teams = currentPageTeams.map((team: Team) => {
            const teamRepos = this.reposForTeams.filter((repo: CodeRepo) => repo.team.toLowerCase() === team.name.toLowerCase());
            const {sast, sca, iac, secrets, gitlab} = this.getRepoScanStatus(teamRepos);

            const teamCloudSubscriptions = this.cloudRowsForTeams.filter((cloudSubscription: CloudSubscription) => cloudSubscription.team.toLowerCase() === team.name.toLowerCase());
            const {cloudScan} = this.getCloudScanStatus(teamCloudSubscriptions);

            return {
                ...team,
                sastStatus: sast,
                scaStatus: sca,
                iacStatus: iac,
                secretsStatus: secrets,
                gitlabStatus: gitlab,
                cloudScanStatus: cloudScan
            };
        });
        this.teamsTemp = [...this.teams];
    }

    onTabSelected(tabIndex: number) {
        this.activeTab = tabIndex;
        if (tabIndex === 1) {
            this.ensureCloudSubscriptionsLoaded();
        }
        if (tabIndex === 2) {
            this.ensureTeamsLoaded();
            this.loadTeamsPage(this.teamsCurrentPage);
            this.ensureReposForTeamsLoaded();
            this.ensureCloudSubscriptionsForTeamsLoaded();
        }
        if (tabIndex === 3) {
            this.ensureRepositoryProvidersLoaded();
        }
    }

    isCloudTabLoading(): boolean {
        return this.cloudLoading;
    }

    isTeamsTabLoading(): boolean {
        return this.teamsLoading || this.teamsTableLoading || this.reposForTeamsLoading || this.cloudRowsForTeamsLoading;
    }

    isProvidersTabLoading(): boolean {
        return this.repositoryProvidersLoading;
    }

    getRepoScanStatus(repos: CodeRepo[]): { sast: string, sca: string, iac: string, secrets: string, dast: string, gitlab:string } {
        const getStatus = (scanType: 'sast' | 'iac' | 'secrets' | 'sca' | 'dast' | 'gitlab'): string => {
            const statuses = repos.map(repo => repo[scanType]);
            if (statuses.includes('DANGER')) {
                return 'DANGER';
            } else if (statuses.includes('WARNING')) {
                return 'WARNING';
            } else if (statuses.every(status => status === 'NOT_PERFORMED')) {
                return 'NOT_PERFORMED';
            } else if (statuses.includes('SUCCESS')) {
                return 'SUCCESS';
            }
            return 'UNKNOWN'; // Default return value for unexpected cases
        };

        return {
            sast: getStatus('sast'),
            sca: getStatus('sca'),
            iac: getStatus('iac'),
            secrets: getStatus('secrets'),
            dast: getStatus('dast'),
            gitlab: getStatus('gitlab')
        };
    }

    getCloudScanStatus(cloudSubscriptions: CloudSubscription[]): { cloudScan: string } {
        const statuses = cloudSubscriptions.map(subscription => subscription.scanStatus);

        if (statuses.includes('DANGER')) {
            return { cloudScan: 'DANGER' };
        } else if (statuses.includes('WARNING')) {
            return { cloudScan: 'WARNING' };
        } else if (statuses.every(status => status === 'NOT_PERFORMED')) {
            return { cloudScan: 'NOT_PERFORMED' };
        } else if (statuses.includes('SUCCESS')) {
            return { cloudScan: 'SUCCESS' };
        }

        return { cloudScan: 'UNKNOWN' };
    }

    initCloudColumns(): void {
        this.cloudColumns = [
            {name: 'Actions', cellTemplate: this.actionsTemplate},
            {prop: 'cloudSubscription', name: 'Cloud Subscription'},
            {prop: 'team', name: 'Team'},
            {prop: 'externalProjectName', name: 'External Project Name'},
            {prop: 'risk', name: 'Risk'}
        ];
    }

    initTeamsColumns(): void {
        this.teamsColumns = [
            {name: 'Actions', cellTemplate: this.actionsTemplate},
            {prop: 'name', name: 'Name'},
            {prop: 'remoteIdentifier', name: 'Remote Identifier'},
            {prop: 'risk', name: 'Risk'}
        ];
    }

    cloudTemp = [...this.cloudRows]
    teamsTemp = [...this.teams]

    updateCloudFilter(event: any) {
        this.cloudSearchTerm = (event.target.value || '').trim();
        this.runDebouncedSearch('cloud');
    }

    updateTeamsFilter(event: any) {
        this.teamsSearchTerm = (event.target.value || '').trim();
        this.runDebouncedSearch('teams');
    }

    updateProviderFilter(event: any) {
        this.providerSearchTerm = (event.target.value || '').trim();
        this.runDebouncedSearch('provider');
    }

    private runDebouncedSearch(target: 'cloud' | 'teams' | 'provider'): void {
        const execute = () => {
            if (target === 'cloud') {
                this.loadCloudSubscriptions(0);
                return;
            }
            if (target === 'teams') {
                this.loadTeamsPage(0);
                return;
            }
            this.ensureRepositoryProvidersLoaded(true);
        };

        let timerRef: ReturnType<typeof setTimeout> | undefined;
        if (target === 'cloud') {
            timerRef = this.cloudSearchDebounceTimer;
        } else if (target === 'teams') {
            timerRef = this.teamsSearchDebounceTimer;
        } else {
            timerRef = this.providerSearchDebounceTimer;
        }

        if (timerRef) {
            clearTimeout(timerRef);
        }

        const nextTimer = setTimeout(execute, DashboardComponent.SEARCH_DEBOUNCE_MS);
        if (target === 'cloud') {
            this.cloudSearchDebounceTimer = nextTimer;
        } else if (target === 'teams') {
            this.teamsSearchDebounceTimer = nextTimer;
        } else {
            this.providerSearchDebounceTimer = nextTimer;
        }
    }

    click(row: any) {
        this.router.navigate(['/show-repo/' + row.id]);
        // alert(JSON.stringify(row));
        // Handle the click event, e.g., navigate or perform actions based on row data
    }

    cloudClick(row: any) {
        this.router.navigate(['/show-cloud-subscription/' + row.id]);
    }

    teamClick(row: any) {
        this.router.navigate(['/show-team/' + row.id]);
    }

    public visibleNewTeam = false;

    closeModal() {
        this.visibleNewTeam = false;
        this.visibleChangeTokenModal = false;
    }

    closeNewTeamModal() {
        this.visibleNewTeam = false;
    }

    handleNewTeam(event: any) {
        this.visibleNewTeam = event;
    }

    createNewTeamModal() {
        this.ensureTeamsLoaded();
        this.visibleNewTeam = true;
    }

    position = 'top-end';
    visibleToast = false;
    percentage = 0;
    toastMessage: string = ""
    toastStatus: string = ""

    toggleToast() {
        this.visibleToast = !this.visibleToast;
    }

    onVisibleChange($event: boolean) {
        this.percentage = $event ? this.percentage : 0;
    }

    onSubmitNewTeam() {
        if (this.newTeamForm.valid) {
            this.teamService.create(this.newTeamForm.value).subscribe({
                next: (response) => {
                    this.toastStatus = "success"
                    this.toastMessage = "Team created Successfully"
                    this.toggleToast();
                    this.loadTeams();
                    if (this.activeTab === 2) {
                        this.loadTeamsPage(this.teamsCurrentPage);
                    }
                },
                error: (error) => {
                    this.toastStatus = "danger"
                    this.toastMessage = "Error during team creation, team already exist or You provided empty name."
                    this.toggleToast();
                }
            });
            this.closeNewTeamModal();
        }
    }

    // Helper method to show toast notifications
    showToast(status: string, message: string) {
        this.toastStatus = status;
        this.toastMessage = message;
        this.toggleToast();
    }

    /**
     * Determines the overall risk status by finding the highest severity among all scans.
     * The order of severity is DANGER > RUNNING > WARNING > SUCCESS > NOT_PERFORMED.
     * @param row The repository data row.
     * @returns The highest severity status string.
     */

    /**
     * Returns the appropriate CSS class for the overall risk indicator's color.
     * @param row The repository data row.
     * @returns A string with the text color class (e.g., 'text-danger').
     */

    /**
     * Returns the CoreUI icon name based on the overall risk status.
     * @param row The repository data row.
     * @returns A string with the icon name (e.g., 'cil-shield-alt').
     */

    /**
     * Returns the appropriate CSS class for a scan block's background color.
     * @param status The status string of a single scan (e.g., 'DANGER').
     * @returns A string with the status class (e.g., 'status-danger').
     */

}