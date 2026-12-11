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
import {FormBuilder, FormControl, FormGroup, FormsModule, ReactiveFormsModule, Validators} from '@angular/forms';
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
import {DatePipe, DOCUMENT, NgClass, NgForOf, NgIf, NgStyle} from "@angular/common";
import {IconSetService, IconSetModule} from "@coreui/icons-angular";
import {brandSet, cilEnvelopeOpen, flagSet, freeSet} from "@coreui/icons";
import {Router, RouterLink} from "@angular/router";
import {AuthService} from "../../service/AuthService";
import {DashboardService} from "../../service/DashboardService";
import {TeamService} from "../../service/TeamService";
import {AppConfigService} from "../../service/AppConfigService";
import {RepositoryKpiStripComponent} from "./components/repository-kpi-strip.component";
import {RepositoryListComponent} from "./components/repository-list.component";
import {AddRepositoriesWizardComponent} from "./components/add-repositories-wizard.component";
import {RiskInventoryComponent} from "../shared/risk-inventory/risk-inventory.component";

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

@Component({
    templateUrl: 'dashboard.component.html',
    styleUrls: ['dashboard.component.scss'],
    standalone: true,
    imports: [
        CardComponent, CardBodyComponent,
        RowComponent, ColComponent, ButtonDirective, IconDirective, FormsModule, ReactiveFormsModule,
        CardHeaderComponent,
        ModalComponent, ModalHeaderComponent, ModalBodyComponent,
        ModalFooterComponent, InputGroupComponent, InputGroupTextDirective,
        FormControlDirective, NgIf, FormSelectDirective, FormDirective, RowDirective,
        ModalTitleDirective, SpinnerComponent, TooltipDirective, NgForOf, ToasterComponent,
        ToastComponent, ToastHeaderComponent, ToastBodyComponent, TabDirective, TabsComponent,
        TabsListComponent, TabsContentComponent, TabPanelComponent, NgClass, RouterLink, DatePipe,
        RepositoryKpiStripComponent, RepositoryListComponent, AddRepositoriesWizardComponent,
        RiskInventoryComponent
    ]
})
export class DashboardComponent implements OnInit {
    private static readonly SEARCH_DEBOUNCE_MS = 300;

    newTeamForm: FormGroup;
    isLoading = false;
    repoUrl: string = "";
    accessToken: string = "";
    teamsForSelect: Team[] = [];
    private allTeams: Team[] = [];
    private teamsLoaded = false;
    private teamsLoading = false;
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
    selectedRepos: any[] = [];
    /** Changes whenever repositories were added or changed, so the list and its numbers load again. */
    repoListVersion = 0;
    /** How far the add-repositories wizard is while it works hidden, or null. */
    addProgress: string | null = null;
    visibleChangeTeamModal = false;
    changeTeamForm: FormGroup;
    visibleChangeTokenModal = false;
    changeTokenForm: FormGroup;

    /** Tabs other than the repositories load their data the first time they are opened. */
    visitedTabs = new Set<number>([0]);
    /** Changes when a team was created, so the teams ranking loads again. */
    teamsVersion = 0;
    providerSearchTerm = '';
    private providerSearchDebounceTimer?: ReturnType<typeof setTimeout>;
    private providerSyncSaving = new Set<number>();
    /** Same hours the API accepts. 0 turns the schedule off. */
    readonly syncIntervalOptions = [
        { hours: 0, label: 'Off' },
        { hours: 1, label: 'Every hour' },
        { hours: 6, label: 'Every 6 hours' },
        { hours: 12, label: 'Every 12 hours' },
        { hours: 24, label: 'Every day' },
        { hours: 72, label: 'Every 3 days' },
        { hours: 168, label: 'Every week' },
    ];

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
                this.teamsLoading = false;
            },
            error: (error: any) => {
                console.error('Error loading teams:', error);
                this.teamsLoading = false;
            }
        });
    }

    onTabSelected(tabIndex: number) {
        this.activeTab = tabIndex;
        this.visitedTabs.add(tabIndex);
        if (tabIndex === 3) {
            this.ensureRepositoryProvidersLoaded();
        }
    }

    isProvidersTabLoading(): boolean {
        return this.repositoryProvidersLoading;
    }

    updateProviderFilter(event: any) {
        this.providerSearchTerm = (event.target.value || '').trim();
        this.runDebouncedSearch('provider');
    }

    private runDebouncedSearch(target: 'provider'): void {
        if (this.providerSearchDebounceTimer) {
            clearTimeout(this.providerSearchDebounceTimer);
        }
        this.providerSearchDebounceTimer = setTimeout(() => this.ensureRepositoryProvidersLoaded(true),
            DashboardComponent.SEARCH_DEBOUNCE_MS);
    }

    openTeam(teamId: string) {
        this.router.navigate(['/show-team', teamId]);
    }

    openCloudSubscription(subscriptionId: string) {
        this.router.navigate(['/show-cloud-subscription', subscriptionId]);
    }

    providerLabel(type: string): string {
        return ({ GITLAB: 'GitLab', GITHUB: 'GitHub', GITEA: 'Gitea', BITBUCKET: 'Bitbucket' } as Record<string, string>)[type] ?? type;
    }

    isProviderSyncSaving(id: number): boolean {
        return this.providerSyncSaving.has(id);
    }

    updateProviderSyncInterval(provider: any, hours: number) {
        const previous = provider.syncIntervalHours ?? 24;
        if (hours === previous || this.providerSyncSaving.has(provider.id)) {
            return;
        }
        this.providerSyncSaving.add(provider.id);
        provider.syncIntervalHours = hours;
        this.dashboardService.updateProviderSyncInterval(provider.id, hours).subscribe({
            next: (updated) => {
                provider.syncIntervalHours = updated?.syncIntervalHours ?? hours;
                this.providerSyncSaving.delete(provider.id);
                this.showToast('success', 'Sync schedule saved.');
            },
            error: () => {
                provider.syncIntervalHours = previous;
                this.providerSyncSaving.delete(provider.id);
                this.showToast('danger', 'Could not save the sync schedule.');
            }
        });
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
                    this.teamsVersion++;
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
}
