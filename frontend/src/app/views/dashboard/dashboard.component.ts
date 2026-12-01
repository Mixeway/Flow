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
import {GitLabService} from "../../service/GitLabService";
import {DashboardService} from "../../service/DashboardService";
import {TeamService} from "../../service/TeamService";
import {gitRepoUrlValidator} from "../../utils/GitRepoUrlValidator";
import {GitHubService} from "../../service/GitHubService";
import {GiteaService} from "../../service/GiteaService";
import {BitbucketService} from "../../service/BitbucketService";
import {CloudService} from "../../service/CloudService";
import {AppConfigService} from "../../service/AppConfigService";
import {RepositoryKpiStripComponent} from "./components/repository-kpi-strip.component";
import {RepositoryListComponent} from "./components/repository-list.component";

interface RepoRow {
    id: number;
    name: string;
    namespace: string;
    repo_url: string;
    imported: boolean;
}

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

interface CreateRepo {
    name: string;
    repoUrl: string;
    accessToken: string;
    remoteId: number;
    team: number;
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
        RepositoryKpiStripComponent, RepositoryListComponent
    ]
})
export class DashboardComponent implements OnInit {
    private static readonly SEARCH_DEBOUNCE_MS = 300;

    @ViewChild('actionsTemplate', {static: true}) actionsTemplate!: TemplateRef<any>;
    @Output() repoImported = new EventEmitter<{ repoUrl: string, accessToken: string }>();
    importRepoForm: FormGroup;
    importSingleRepoForm: FormGroup;
    newTeamForm: FormGroup;
    isLoading = false;
    repoUrl: string = "";
    accessToken: string = "";
    selectedRepo: string = "GitLab";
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
    public visibleConnectProvider = false;
    connectProviderForm: FormGroup;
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
    visibleChangeTeamModal = false;
    changeTeamForm: FormGroup;
    visibleChangeTokenModal = false;
    changeTokenForm: FormGroup;




    repoRows: RepoRow[] = []
    allImportRepoRows: RepoRow[] = [];
    filteredImportRepoRows: RepoRow[] = [];
    importRepoSearchTerm = '';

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
    importRepoTotalCount = 0;
    importRepoPageSize = 50;
    importRepoCurrentPage = 0;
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
        private gitLabService: GitLabService,
        private dashboardService: DashboardService,
        private teamService: TeamService,
        private gitHubService: GitHubService,
        private giteaService: GiteaService,
        private bitbucketService: BitbucketService,
        private cloudService: CloudService,
        private appInfoService: AppConfigService
    ) {
        // iconSet singleton
        iconSet.icons = {...freeSet, ...iconSet, ...brandSet};
        this.importRepoForm = this.fb.group({
            repoUrl: ['', [Validators.required, Validators.pattern('https?://.+')]],
            accessToken: ['', Validators.required],
            team: ['', Validators.required],
            repoType: ['gitlab', Validators.required]
        });
        this.importSingleRepoForm = this.fb.group({
            repoUrl: ['', [Validators.required, gitRepoUrlValidator()]],
            accessToken: ['', Validators.required],
            team: ['', Validators.required],
            repoType: ['gitlab', Validators.required]
        });
        this.newTeamForm = this.fb.group({
            name: ['', Validators.required],
            remoteIdentifier: ['']
        });
        this.connectProviderForm = this.fb.group({
            providerType: ['GITHUB', Validators.required],
            apiUrl: ['', Validators.required],
            accessToken: ['', Validators.required],
            defaultTeamId: ['', Validators.required]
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

    // Add methods to handle the new modal
    connectProviderModal() {
        this.ensureTeamsLoaded();
        this.visibleConnectProvider = true;
    }

    handleConnectProviderChange(event: boolean) {
        this.visibleConnectProvider = event;
    }


// Add the submission logic
    onSubmitConnectProvider() {
        if (this.connectProviderForm.invalid) {
            this.showToast("danger", "Please fill all fields for the provider connection.");
            return;
        }
        const formData = this.connectProviderForm.value;

        // A new service method in DashboardService would be needed
        this.dashboardService.connectProvider(formData).subscribe({
            next: () => {
                this.showToast("success", "Provider connected successfully. Initial sync has started.");
                this.visibleConnectProvider = false;
            },
            error: (err) => {
                this.showToast("danger", `Connection failed: ${err.error.message || 'Please check details and try again.'}`);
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
                if (this.allImportRepoRows.length) {
                    this.updateImportRepoRows(this.allImportRepoRows);
                }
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

    updateFilterRepo(event: any) {
        this.importRepoSearchTerm = (event?.target?.value || '').toLowerCase().trim();
        this.applyImportRepoFilter();
    }

    onImportRepoPage(event: { offset: number }) {
        const requestedPage = event?.offset ?? 0;
        if (requestedPage === this.importRepoCurrentPage) {
            return;
        }
        this.loadImportReposPage(requestedPage);
    }

    loadImportReposPage(page = 0) {
        if (this.allImportRepoRows.length > 0) {
            this.importRepoCurrentPage = page;
            this.refreshImportRepoView();
            return;
        }

        this.isLoading = true;

        if (this.selectedRepo === 'GitLab') {
            this.gitLabService.getAllProjects(this.accessToken).subscribe({
                next: (projects) => this.updateImportRepoRows(projects.map((proj: any) => ({
                    id: proj.id,
                    name: proj.name,
                    repo_url: proj.web_url,
                    namespace: proj.path_with_namespace,
                    imported: false
                }))),
                error: (error) => this.handleImportRepoPageError(error),
                complete: () => this.isLoading = false
            });
        } else if (this.selectedRepo === 'GitHub') {
            this.gitHubService.getAllRepositories(this.accessToken).subscribe({
                next: (projects) => this.updateImportRepoRows(projects.map((proj: any) => ({
                    id: proj.id,
                    name: proj.name,
                    repo_url: proj.web_url,
                    namespace: proj.path_with_namespace,
                    imported: false
                }))),
                error: (error) => this.handleImportRepoPageError(error),
                complete: () => this.isLoading = false
            });
        } else if (this.selectedRepo === 'Gitea') {
            this.giteaService.getAllRepositories(this.accessToken).subscribe({
                next: (projects) => this.updateImportRepoRows(projects.map((proj: any) => ({
                    id: proj.id,
                    name: proj.name,
                    repo_url: proj.web_url,
                    namespace: proj.path_with_namespace,
                    imported: false
                }))),
                error: (error) => this.handleImportRepoPageError(error),
                complete: () => this.isLoading = false
            });
        } else if (this.selectedRepo === 'Bitbucket') {
            this.bitbucketService.getAllRepositories(this.accessToken).subscribe({
                next: (projects) => this.updateImportRepoRows(projects.map((proj: any) => ({
                    id: proj.id,
                    name: proj.name,
                    repo_url: proj.web_url,
                    namespace: proj.path_with_namespace,
                    imported: false
                }))),
                error: (error) => this.handleImportRepoPageError(error),
                complete: () => this.isLoading = false
            });
        } else {
            this.isLoading = false;
            this.toastStatus = "danger";
            this.toastMessage = "Unknown repo type.";
            this.toggleToast();
        }
    }

    private updateImportRepoRows(repos: RepoRow[]) {
        this.allImportRepoRows = repos.map((repo) => ({
            ...repo,
            imported: this.reposForTeams.some(row => row.repo_url === repo.repo_url)
        }));
        this.applyImportRepoFilter();
    }

    private applyImportRepoFilter() {
        if (!this.importRepoSearchTerm) {
            this.filteredImportRepoRows = [...this.allImportRepoRows];
        } else {
            this.filteredImportRepoRows = this.allImportRepoRows.filter((repo) =>
                repo.name.toLowerCase().includes(this.importRepoSearchTerm) ||
                repo.namespace.toLowerCase().includes(this.importRepoSearchTerm) ||
                repo.repo_url.toLowerCase().includes(this.importRepoSearchTerm)
            );
        }
        this.importRepoCurrentPage = 0;
        this.refreshImportRepoView();
    }

    private refreshImportRepoView() {
        const start = this.importRepoCurrentPage * this.importRepoPageSize;
        const end = start + this.importRepoPageSize;
        this.importRepoTotalCount = this.filteredImportRepoRows.length;
        this.repoRows = this.filteredImportRepoRows.slice(start, end);
    }

    private handleImportRepoPageError(error: any) {
        console.error('Error fetching repositories page:', error);
        this.toastStatus = "danger";
        this.toastMessage = "Error fetching repositories from provider.";
        this.toggleToast();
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

    public visible = false;
    public visibleSingleRepoModal = false;
    public visibleList = false;
    public visibleNewTeam = false;

    importRepoModal() {
        this.ensureTeamsLoaded();
        this.visible = !this.visible;
    }

    handleImportRepoChange(event: any) {
        this.visible = event;
    }

    handleListRepoChange(event: any) {
        //this.visible = false;
        this.visibleList = event;
    }

    closeModal() {
        this.visible = false;
        this.visibleList = false;
        this.visibleNewTeam = false;
        this.visibleSingleRepoModal = false;
        this.visibleConnectProvider = false; // Add this line
        this.visibleChangeTokenModal = false;
    }

    closeNewTeamModal() {
        this.visibleNewTeam = false;
    }

    onSubmit(): void {
        if (this.importRepoForm.valid) {
            this.repoImported.emit(this.importRepoForm.value);
            this.repoUrl = this.importRepoForm.value.repoUrl;  // Store repoUrl
            this.accessToken = this.importRepoForm.value.accessToken;  // Store accessToken
            this.importRepoCurrentPage = 0;
            this.importRepoTotalCount = 0;
            this.importRepoSearchTerm = '';
            this.repoRows = [];
            this.allImportRepoRows = [];
            this.filteredImportRepoRows = [];

            if (this.selectedRepo === 'GitLab') {
                this.gitLabService.setApiUrl(this.repoUrl);
            } else if (this.selectedRepo === 'GitHub') {
                this.gitHubService.setApiUrl(this.repoUrl);
            } else if (this.selectedRepo === 'Gitea') {
                this.giteaService.setApiUrl(this.repoUrl);
            } else if (this.selectedRepo === 'Bitbucket') {
                this.bitbucketService.setApiUrl(this.repoUrl);
            } else {
                this.toastStatus = "danger"
                this.toastMessage = "Unknown repo type."
                this.toggleToast();
                return;
            }

            this.visible = false;
            this.visibleList = true;
            this.ensureReposForTeamsLoaded(true);
            this.loadImportReposPage(0);
        }
    }

    importRepo(row: any) {
        this.visible=false;
        var repoObject: CreateRepo = {
            name: row.namespace,
            remoteId: row.id,
            repoUrl: this.repoUrl,
            accessToken: this.accessToken,
            team: this.importRepoForm.value.team,
        }
        if (this.selectedRepo === 'GitHub') {
            repoObject.repoUrl = this.gitHubService.gitHubApiUrl
        } else if (this.selectedRepo === 'Gitea') {
            repoObject.repoUrl = this.repoUrl
        } else if (this.selectedRepo === 'Bitbucket') {
            repoObject.repoUrl = this.bitbucketService.getApiUrl()
        }
        row.imported = true;
        const importedUrl = row.repo_url;
        this.allImportRepoRows = this.allImportRepoRows.map(repo => ({
            ...repo,
            imported: repo.repo_url === importedUrl ? true : repo.imported
        }));
        this.filteredImportRepoRows = this.filteredImportRepoRows.map(repo => ({
            ...repo,
            imported: repo.repo_url === importedUrl ? true : repo.imported
        }));
        this.refreshImportRepoView();
        this.dashboardService.createRepo(repoObject, this.selectedRepo.toLowerCase()).subscribe({
            next: (response) => {
                this.toastStatus = "success"
                this.toastMessage = "Successfully imported repo: " + this.repoUrl
                this.toggleToast();
                this.repoListVersion++;
            },
            error: (error) => {
                this.toastStatus = "danger"
                this.toastMessage = this.resolveRepoImportErrorMessage(error)
                this.toggleToast();
            }
        });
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
        //this.visible = $event;
        this.percentage = !this.visible ? 0 : this.percentage;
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

    importSingleRepoModal() {
        this.ensureTeamsLoaded();
        this.visibleSingleRepoModal = true;
    }

    selectRepoType(type: string) {
        this.selectedRepo = type;
    }

    handleImportSingleRepoChange(event: boolean) {
        this.visibleSingleRepoModal = event;
    }

    onSubmitSingleRepo() {
        if (this.importSingleRepoForm.invalid) {
            this.showToast("danger", "Please fill in all required fields correctly.");
            return;
        }

        const {repoUrl, accessToken, team} = this.importSingleRepoForm.value;

        if (this.selectedRepo === 'GitLab') {
            // Set the base API URL based on the repo URL
            this.gitLabService.setApiUrl(repoUrl);
            // Get the project details
            this.gitLabService.getProjectDetailsFromUrl(repoUrl, accessToken).subscribe({
                next: (response) => {
                    if (!response || !response.id) {
                        this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                        return;
                    }
                    const strippedRepoUrl = this.getBaseUrl(repoUrl);

                    const repoObject: CreateRepo = {
                        name: response.name,
                        remoteId: response.id,
                        repoUrl: strippedRepoUrl,
                        accessToken,
                        team,
                    };

                    this.dashboardService.createRepo(repoObject, this.selectedRepo.toLowerCase()).subscribe({
                        next: () => {
                            this.showToast("success", `Successfully imported repo: ${repoUrl}`);
                            this.repoListVersion++;
                            this.visibleSingleRepoModal = false;
                        },
                        error: (error) => {
                            this.showToast("danger", this.resolveRepoImportErrorMessage(error));
                        },
                    });
                },
                error: () => {
                    this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                }
            });
        } else if (this.selectedRepo === 'Gitea') {
            // Set the base API URL based on the repo URL
            this.giteaService.setApiUrl(repoUrl);
            // Get the repository details
            this.giteaService.getRepositoryDetailsFromUrl(repoUrl, accessToken).subscribe({
                next: (response) => {
                    if (!response || !response.id) {
                        this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                        return;
                    }
                    const strippedRepoUrl = this.getBaseUrl(repoUrl);

                    const repoObject: CreateRepo = {
                        name: response.full_name,
                        remoteId: response.id,
                        repoUrl: strippedRepoUrl,
                        accessToken,
                        team,
                    };

                    this.dashboardService.createRepo(repoObject, this.selectedRepo.toLowerCase()).subscribe({
                        next: () => {
                            this.showToast("success", `Successfully imported repo: ${repoUrl}`);
                            this.repoListVersion++;
                            this.visibleSingleRepoModal = false;
                        },
                        error: (error) => {
                            this.showToast("danger", this.resolveRepoImportErrorMessage(error));
                        },
                    });
                },
                error: () => {
                    this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                }
            });
        } else if (this.selectedRepo === 'GitHub') {
            this.gitHubService.setApiUrl(repoUrl);
            this.gitHubService.getRepositoryDetailsFromUrl(repoUrl, accessToken).subscribe({
                next: (response) => {
                    if (!response || !response.id) {
                        this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                        return;
                    }
                    const strippedRepoUrl = this.getBaseUrl(repoUrl);

                    const repoObject: CreateRepo = {
                        name: response.full_name,
                        remoteId: response.id,
                        repoUrl: this.gitHubService.getApiUrl(),
                        accessToken,
                        team,
                    };

                    this.dashboardService.createRepo(repoObject, this.selectedRepo.toLowerCase()).subscribe({
                        next: () => {
                            this.showToast("success", `Successfully imported repo: ${repoUrl}`);
                            this.repoListVersion++;
                            this.visibleSingleRepoModal = false;
                        },
                        error: (error) => {
                            this.showToast("danger", this.resolveRepoImportErrorMessage(error));
                        },
                    });
                },
                error: () => {
                    this.showToast("danger", "Problem loading Git repo details. Make sure that both URL to repo and AccessToken are correct.");
                }
            });
        } else if (this.selectedRepo === 'Bitbucket') {
            this.bitbucketService.setApiUrl(repoUrl);
            this.bitbucketService.getRepositoryDetailsFromUrl(repoUrl, accessToken).subscribe({
                next: (response) => {
                    if (!response || !response.id) {
                        this.showToast("danger", "Problem loading Bitbucket repo details. Make sure that both URL to repo and AccessToken are correct.");
                        return;
                    }

                    const repoObject: CreateRepo = {
                        name: response.full_name,
                        remoteId: response.id,
                        repoUrl: this.bitbucketService.getApiUrl(),
                        accessToken,
                        team,
                    };

                    this.dashboardService.createRepo(repoObject, this.selectedRepo.toLowerCase()).subscribe({
                        next: () => {
                            this.showToast("success", `Successfully imported repo: ${repoUrl}`);
                            this.repoListVersion++;
                            this.visibleSingleRepoModal = false;
                        },
                        error: (error) => {
                            this.showToast("danger", this.resolveRepoImportErrorMessage(error));
                        },
                    });
                },
                error: () => {
                    this.showToast("danger", "Problem loading Bitbucket repo details. Make sure that both URL to repo and AccessToken are correct.");
                }
            });
        }
    }

    // Helper method to show toast notifications
    showToast(status: string, message: string) {
        this.toastStatus = status;
        this.toastMessage = message;
        this.toggleToast();
    }

    private resolveRepoImportErrorMessage(error: any): string {
        const apiMessage = error?.error?.status || error?.error?.message;
        if (typeof apiMessage === 'string' && apiMessage.trim().length > 0) {
            return apiMessage;
        }
        return "Problem during repo import. If it will keep occurring contact system administrator.";
    }

    // Helper method to get the base URL
    private getBaseUrl(url: string): string {
        try {
            const parsedUrl = new URL(url);
            return parsedUrl.port ? `${parsedUrl.protocol}//${parsedUrl.host}` : `${parsedUrl.protocol}//${parsedUrl.hostname}`;
        } catch (e) {
            console.error("Invalid URL provided:", e);
            return url;  // Return the original URL if there's an error parsing it
        }
    }

    // Helper methods for provider-specific placeholders and examples
    getRepoUrlPlaceholder(): string {
        if (this.selectedRepo === 'GitLab') {
            return 'https://gitlab.com/namespace/project';
        } else if (this.selectedRepo === 'GitHub') {
            return 'https://github.com/username/repo';
        } else if (this.selectedRepo === 'Gitea') {
            return 'https://gitea.example.com/username/repo';
        } else if (this.selectedRepo === 'Bitbucket') {
            return 'https://bitbucket.org/workspace/repo';
        }
        return 'https://example.com/username/repo';
    }

    getRepoUrlExample(): string {
        if (this.selectedRepo === 'GitLab') {
            return 'https://gitlab.com/namespace/project';
        } else if (this.selectedRepo === 'GitHub') {
            return 'https://github.com/username/repo';
        } else if (this.selectedRepo === 'Gitea') {
            return 'https://gitea.example.com/username/repo';
        } else if (this.selectedRepo === 'Bitbucket') {
            return 'https://bitbucket.org/workspace/repo';
        }
        return 'https://example.com/username/repo';
    }

    getBaseUrlPlaceholder(): string {
        if (this.selectedRepo === 'GitLab') {
            return 'https://gitlab.com';
        } else if (this.selectedRepo === 'GitHub') {
            return 'https://github.com';
        } else if (this.selectedRepo === 'Gitea') {
            return 'https://gitea.example.com';
        } else if (this.selectedRepo === 'Bitbucket') {
            return 'https://bitbucket.org';
        }
        return 'https://example.com';
    }

    getBaseUrlExample(): string {
        if (this.selectedRepo === 'GitLab') {
            return 'https://gitlab.com';
        } else if (this.selectedRepo === 'GitHub') {
            return 'https://github.com';
        } else if (this.selectedRepo === 'Gitea') {
            return 'https://gitea.example.com';
        } else if (this.selectedRepo === 'Bitbucket') {
            return 'https://bitbucket.org';
        }
        return 'https://example.com';
    }

    getTokenInstructions(): string {
        if (this.selectedRepo === 'GitLab') {
            return 'Create token at GitLab > Settings > Access Tokens';
        } else if (this.selectedRepo === 'GitHub') {
            return 'Create token at GitHub > Settings > Developer settings > Personal access tokens';
        } else if (this.selectedRepo === 'Gitea') {
            return 'Create token at Gitea > Settings > Applications > Generate New Token';
        } else if (this.selectedRepo === 'Bitbucket') {
            return 'For App Password use format username:app_password. For OAuth/Access Token paste the token directly.';
        }
        return 'Create a personal access token';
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