import {Component, OnDestroy, OnInit} from '@angular/core';
import {Subscription, switchMap, timer} from "rxjs";
import {
    BadgeComponent,
    ButtonCloseDirective,
    ButtonDirective,
    CardBodyComponent,
    CardComponent,
    ColComponent,
    FormCheckComponent,
    FormCheckInputDirective,
    FormCheckLabelDirective,
    FormControlDirective,
    FormDirective,
    FormFeedbackComponent,
    FormLabelDirective,
    FormSelectDirective,
    GutterDirective,
    ModalBodyComponent,
    ModalComponent,
    ModalFooterComponent,
    ModalHeaderComponent,
    ModalTitleDirective,
    ProgressComponent,
    RowComponent,
    RowDirective,
    TabDirective,
    TableDirective,
    TabPanelComponent,
    TabsComponent,
    TabsContentComponent,
    TabsListComponent,
    ToastBodyComponent,
    ToastComponent,
    ToasterComponent,
    ToastHeaderComponent
} from "@coreui/angular";
import {DatePipe, NgForOf, NgIf} from "@angular/common";
import {IconDirective} from "@coreui/icons-angular";
import {NgxDatatableModule} from "@swimlane/ngx-datatable";
import {FormBuilder, FormGroup, FormsModule, ReactiveFormsModule, Validators} from "@angular/forms";
import {AuthService} from "../../service/AuthService";
import {SettingsService, SlaConfig} from "../../service/SettingsService";
import {Router} from "@angular/router";
import {UserService} from "../../service/UserService";
import {AppConfigService} from "../../service/AppConfigService";
import {OrganizationService} from "../../service/OrganizationService";
import {
    InactiveTokenCheckStatus,
    InactiveTokenReport,
    InactiveTokenStatus,
    RepoService
} from "../../service/RepoService";

const INACTIVE_TOKEN_POLL_INTERVAL_MS = 4000;

interface AdminRepoTokenRow {
    id: number;
    target: string;
    repo_url: string;
    team: string;
}

@Component({
  selector: 'app-admin-settings',
  standalone: true,
    imports: [
        BadgeComponent,
        CardBodyComponent,
        CardComponent,
        ColComponent,
        DatePipe,
        FormCheckComponent,
        FormCheckInputDirective,
        FormCheckLabelDirective,
        FormLabelDirective,
        FormSelectDirective,
        IconDirective,
        NgForOf,
        NgIf,
        NgxDatatableModule,
        ReactiveFormsModule,
        RowComponent,
        TabDirective,
        TabPanelComponent,
        TabsComponent,
        TabsContentComponent,
        TabsListComponent,
        FormFeedbackComponent,
        FormControlDirective,
        GutterDirective,
        FormDirective,
        RowDirective,
        FormsModule,
        ButtonDirective,
        ToastBodyComponent,
        ToastComponent,
        ToastHeaderComponent,
        ToasterComponent,
        ModalComponent,
        ModalHeaderComponent,
        ModalBodyComponent,
        ModalFooterComponent,
        ModalTitleDirective,
        ButtonCloseDirective,
        TableDirective,
        ProgressComponent
    ],
  templateUrl: './admin-settings.component.html',
  styleUrl: './admin-settings.component.scss'
})
export class AdminSettingsComponent implements OnInit, OnDestroy {
    // For Scanner Configuration Tab
    softwareComponent: string = 'embedded';
    isEmbededDTChecked: boolean = true;
    isExternalDTChecked: boolean = false;
    isOtherSCAChecked: boolean = false;
    dependencyTrackUrl: string = '';
    apiKey: string = '';

    sast: string = 'bearer';
    iac: string = 'kics';
    secretsLeakage: string = 'gitleaks';
    dast: string = 'dast';

    // For SMTP and Notifications Tab
    smtpEnabled: boolean = false;
    smtpHost: string = '';
    smtpPort: number | null = null;
    smtpUsername: string = '';
    smtpPassword: string = '';
    smtpTls: boolean = false;
    smtpStartTls: boolean = false;
    customStylesValidated = false;
    scaConfigForm: any;
    smtpConfigForm: any;

    // For Wiz Configuration
    isWizEnabled: boolean = false;
    wizConfigForm: any;

    isGithubAdvancedSecurityEnabled: boolean = false;
    // Organization management
    organizations: any[] = [];
    availableUsers: any[] = [];
    selectedOrg: any = null;
    selectedOrgTeams: any[] = [];
    selectedOrgUsers: any[] = [];
    orgModalVisible = false;
    deleteModalVisible = false;
    detailsModalVisible = false;
    editMode = false;
    organizationForm: FormGroup;

    // Application run mode
    appRunMode: string = 'SAAS';


    settings: any;

    // For Authentication Tab
    authType: string = 'userPass';

    // For Other Configuration Tab
    geminiApiKey: string = 'API Key';

    /** Remediation SLA per severity in days; null means no SLA is tracked. */
    slaConfig: SlaConfig = { criticalDays: 14, highDays: 30, mediumDays: null, lowDays: null };
    readonly llmSeverityOptions = [
        { id: 'CRITICAL', label: 'Critical' },
        { id: 'HIGH', label: 'High' },
        { id: 'MEDIUM', label: 'Medium' },
        { id: 'LOW', label: 'Low' },
        { id: 'INFO', label: 'Info' },
    ];
    private readonly defaultLlmSeverities = ['CRITICAL', 'HIGH'];
    llmSources: Array<{
        source: string;
        label: string;
        enabled: boolean;
        apiUrl: string;
        apiKey: string;
        model: string;
        contextWindow: number;
        scanConcurrency: number;
        batchTimeoutMinutes: number;
        severities: string[];
        reasoningEffort: string;
        disableThinking: boolean;
        sendRawValue: boolean;
    }> = [
        { source: 'SAST', label: 'SAST', enabled: false, apiUrl: '', apiKey: '', model: '', contextWindow: 16384, scanConcurrency: 2, batchTimeoutMinutes: 30, severities: ['CRITICAL', 'HIGH'], reasoningEffort: 'medium', disableThinking: true, sendRawValue: false },
        { source: 'SCA', label: 'SCA', enabled: false, apiUrl: '', apiKey: '', model: '', contextWindow: 8192, scanConcurrency: 2, batchTimeoutMinutes: 30, severities: ['CRITICAL', 'HIGH'], reasoningEffort: 'medium', disableThinking: true, sendRawValue: false },
        { source: 'IAC', label: 'IaC', enabled: false, apiUrl: '', apiKey: '', model: '', contextWindow: 8192, scanConcurrency: 2, batchTimeoutMinutes: 30, severities: ['CRITICAL', 'HIGH'], reasoningEffort: 'medium', disableThinking: true, sendRawValue: false },
        { source: 'SECRETS', label: 'Secrets', enabled: false, apiUrl: '', apiKey: '', model: '', contextWindow: 8192, scanConcurrency: 2, batchTimeoutMinutes: 30, severities: ['CRITICAL', 'HIGH'], reasoningEffort: 'medium', disableThinking: true, sendRawValue: false },
        { source: 'DAST', label: 'DAST', enabled: false, apiUrl: '', apiKey: '', model: '', contextWindow: 8192, scanConcurrency: 2, batchTimeoutMinutes: 30, severities: ['CRITICAL', 'HIGH'], reasoningEffort: 'medium', disableThinking: true, sendRawValue: false },
    ];
    repoTokenSearchTerm: string = '';
    repoTokenValue: string = '';
    repoTokenRows: AdminRepoTokenRow[] = [];
    filteredRepoTokenRows: AdminRepoTokenRow[] = [];
    selectedRepoTokenIds: number[] = [];
    repoTokenLoading: boolean = false;
    repoTokenSaving: boolean = false;
    repoDeleting: boolean = false;
    deleteReposModalVisible: boolean = false;
    deleteReposConfirmationText: string = '';

    inactiveTokenReport: InactiveTokenReport | null = null;
    inactiveTokenChecking: boolean = false;
    inactiveTokenCheckStatus: InactiveTokenCheckStatus | null = null;
    private inactiveTokenPollSubscription?: Subscription;

    constructor(private fb: FormBuilder, private authService: AuthService, private settingsService: SettingsService,
                private router: Router,
                private organizationService: OrganizationService,
                private appConfigService: AppConfigService,
                private userService: UserService,
                private repoService: RepoService) {
        this.scaConfigForm = this.fb.group({
            scaTypeEmbedded: [true],
            scaTypeExternal: [false],
            scaApiUrl: [''],
            scaApiKey: ['']
        });
        this.smtpConfigForm = this.fb.group({
            enabled: [false],
            hostname: [''],
            port: [587],
            username: [''],
            password: [''],
            tls: [false],
            startls: [false]
        });
        this.wizConfigForm = this.fb.group({
            enabled: [false],
            clientId: [''],
            secret: ['']
        });
        this.organizationForm = this.fb.group({
            id: [null],
            name: ['', Validators.required],
            planType: ['FREE'],
            adminUserId: ['', Validators.required],
            active: [true]
        });
    }

    ngOnInit() {
        this.authService.hcAdmin().subscribe({
            next: () => {
                // Health check passed, proceed with loading the dashboard
            },
            error: () => {
                // Health check failed, redirect to login
                this.router.navigate(['/login']);
            }
        });
        this.loadSettings();
        this.loadOrganizations();
        this.loadAvailableUsers();
        this.loadAppRunMode();
        this.loadRepositoriesForTokenUpdate();
        this.loadInactiveTokenCheckStatus();
    }

    ngOnDestroy() {
        this.inactiveTokenPollSubscription?.unsubscribe();
    }

    onWizToggleChange() {
        this.isWizEnabled = !this.isWizEnabled;
        this.wizConfigForm.patchValue({enabled: this.isWizEnabled});
    }

    configWiz() {
        if (this.wizConfigForm.valid) {
            this.settingsService.changeWiz(this.wizConfigForm.value).subscribe({
                next: (response) => {
                    this.toastStatus = "success";
                    this.toastMessage = "Successfully changed Wiz Scanner Settings";
                    this.toggleToast();
                },
                error: (error) => {
                    this.toastStatus = "danger";
                    this.toastMessage = "Problem changing configuration for Wiz Scanner. Please check your inputs.";
                    this.toggleToast();
                }
            });
        }
    }

    configGithubAdvancedSecurity() {
        this.settingsService.changeGithubAdvancedSecurity({enabled: this.isGithubAdvancedSecurityEnabled}).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = "Successfully changed GitHub Advanced Security Settings";
                this.toggleToast();
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Problem changing configuration for GitHub Advanced Security.";
                this.toggleToast();
            }
        });
    }

    changeEmbededDT(){
        this.isEmbededDTChecked = true;
        this.scaConfigForm.patchValue({scaTypeEmbedded: true})
        this.scaConfigForm.patchValue({scaTypeExternal: false})
        //this.scaConfigForm.value.scaTypeEmbedded = true;
        this.isExternalDTChecked = false;
        //this.scaConfigForm.value.scaTypeExternal = false;
        this.dependencyTrackUrl = '';
        this.apiKey = '';
    }

    changeExternalDT(){
        this.isExternalDTChecked = true;
        this.isEmbededDTChecked = false;
        this.scaConfigForm.patchValue({scaTypeEmbedded: false})
        this.scaConfigForm.patchValue({scaTypeExternal: true})

    }


    onSastChange(component: string) {
        this.sast = component;
    }
    onDastChange(component: string) {
        this.dast = component;
    }

    onIacChange(component: string) {
        this.iac = component;
    }

    onSecretsLeakageChange(component: string) {
        this.secretsLeakage = component;
    }

    onSmtpToggleChange() {
        this.smtpEnabled = !this.smtpEnabled;
        this.smtpConfigForm.patchValue({enabled: this.smtpEnabled})
    }

    configSca() {
        if (this.scaConfigForm.valid ) {
            this.settingsService.changeSca(this.scaConfigForm.value).subscribe({
                next: (response) => {
                    this.toastStatus = "success"
                    this.toastMessage = "Successfully changed SCA Settings"
                    this.toggleToast();
                    },
                error: (error) => {
                    this.toastStatus = "danger"
                    this.toastMessage = "Problem changing configuration for SCA. One of the options should be set."
                    this.toggleToast();
                }
            });

        }
    }

    sonfigSMTP() {
        if (this.smtpConfigForm.valid ) {
            this.settingsService.changeSmtp(this.smtpConfigForm.value).subscribe({
                next: (response) => {
                    this.toastStatus = "success"
                    this.toastMessage = "Successfully changed SMTP Settings"
                    this.toggleToast();
                },
                error: (error) => {
                    this.toastStatus = "danger"
                    this.toastMessage = "Problem changing configuration for SMTP. One of the options should be set."
                    this.toggleToast();
                }
            });

        }
    }

    private loadSettings() {
        this.settingsService.get().subscribe({
            next: (response) => {
                this.settings  =response;
                this.scaConfigForm.patchValue({scaTypeEmbedded: this.settings.scaModeEmbeded})
                this.scaConfigForm.patchValue({scaTypeExternal: this.settings.scaModeExternal})
                this.scaConfigForm.patchValue({scaApiUrl: this.settings.scaApiUrl})
                this.scaConfigForm.patchValue({scaApiKey: "************"})

                this.smtpConfigForm.patchValue({enabled: this.settings.enableSmtp})
                this.smtpConfigForm.patchValue({hostname: this.settings.smtpHostname})
                this.smtpConfigForm.patchValue({port: this.settings.smtpPort})
                this.smtpConfigForm.patchValue({username: this.settings.smtpUsername})
                this.smtpConfigForm.patchValue({password: "************"})
                this.smtpConfigForm.patchValue({tls: this.settings.smtpTls})
                this.smtpConfigForm.patchValue({startls: this.settings.smtpStarttls})
                this.smtpEnabled = this.settings.enableSmtp;
                this.isExternalDTChecked = this.settings.scaModeExternal;

                // Add Wiz settings
                this.wizConfigForm.patchValue({enabled: this.settings.enableWiz});
                this.wizConfigForm.patchValue({clientId: this.settings.wizClientId});
                this.wizConfigForm.patchValue({secret: "************"});
                this.isWizEnabled = this.settings.enableWiz;
                this.isGithubAdvancedSecurityEnabled = this.settings.enableGithubAdvancedSecurity;

                this.geminiApiKey = this.settings.geminiApiKey || '';
                this.applyLlmSources(this.settings.llmSources);

            }
        });
        this.loadSlaConfig();
    }

    private loadSlaConfig() {
        this.settingsService.getSlaConfig().subscribe({
            next: (response) => {
                this.slaConfig = response;
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to load SLA configuration";
                this.toggleToast();
            }
        });
    }

    saveSlaConfiguration() {
        const normalise = (value: any): number | null => {
            // Empty input means "no SLA for this severity", which the API expects as null.
            if (value === null || value === undefined || value === '') {
                return null;
            }
            const days = Number(value);
            return Number.isFinite(days) && days > 0 ? Math.floor(days) : null;
        };

        const payload: SlaConfig = {
            criticalDays: normalise(this.slaConfig.criticalDays),
            highDays: normalise(this.slaConfig.highDays),
            mediumDays: normalise(this.slaConfig.mediumDays),
            lowDays: normalise(this.slaConfig.lowDays),
        };

        this.settingsService.changeSlaConfig(payload).subscribe({
            next: () => {
                this.slaConfig = payload;
                this.toastStatus = "success";
                this.toastMessage = "Successfully changed remediation SLA";
                this.toggleToast();
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Problem saving SLA configuration. Days must be between 1 and 3650.";
                this.toggleToast();
            }
        });
    }

    position = 'top-end';
    visible = false;
    percentage = 0;
    toastMessage: string = ""
    toastStatus: string = ""

    toggleToast() {
        this.visible = !this.visible;
    }

    onVisibleChange($event: boolean) {
        this.visible = $event;
        this.percentage = !this.visible ? 0 : this.percentage;
    }

    // Organizations Management Methods
    loadOrganizations() {
        this.organizationService.getAllOrganizations().subscribe({
            next: (data) => {
                this.organizations = data;
            },
            error: (error) => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to load organizations";
                this.toggleToast();
            }
        });
    }

    loadAvailableUsers() {
        this.userService.get().subscribe({
            next: (data) => {
                this.availableUsers = data;
            },
            error: (error) => {
                console.error("Failed to load users:", error);
            }
        });
    }

    loadAppRunMode() {
        this.appConfigService.getRunMode().subscribe({
            next: (data) => {
                this.appRunMode = data;
            },
            error: (error) => {
                console.error("Failed to load run mode:", error);
            }
        });
    }

    openNewOrgModal() {
        this.editMode = false;
        this.organizationForm.reset({
            planType: 'FREE',
            active: true
        });
        this.orgModalVisible = true;
    }


    editOrganization(org: any) {
        this.editMode = true;
        this.selectedOrg = org;

        // Get the admin user
        this.organizationService.getOrganizationAdmin(org.id).subscribe({
            next: (user) => {
                this.organizationForm.patchValue({
                    id: org.id,
                    name: org.name,
                    planType: org.planType,
                    adminUserId: user ? user.id : '',
                    active: org.active
                });
                this.orgModalVisible = true;
            },
            error: (error) => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to load organization admin";
                this.toggleToast();
            }
        });
    }

    saveOrganization() {
        if (this.organizationForm.valid) {
            const orgData = this.organizationForm.value;

            if (this.editMode) {
                this.organizationService.updateOrganization(orgData).subscribe({
                    next: () => {
                        this.orgModalVisible = false;
                        this.loadOrganizations();
                        this.toastStatus = "success";
                        this.toastMessage = "Organization updated successfully";
                        this.toggleToast();
                    },
                    error: (error) => {
                        this.toastStatus = "danger";
                        this.toastMessage = "Failed to update organization";
                        this.toggleToast();
                    }
                });
            } else {
                this.organizationService.createOrganization(orgData).subscribe({
                    next: () => {
                        this.orgModalVisible = false;
                        this.loadOrganizations();
                        this.toastStatus = "success";
                        this.toastMessage = "Organization created successfully";
                        this.toggleToast();
                    },
                    error: (error) => {
                        this.toastStatus = "danger";
                        this.toastMessage = "Failed to create organization";
                        this.toggleToast();
                    }
                });
            }
        }
    }

    confirmDeleteOrganization(org: any) {
        this.selectedOrg = org;
        this.deleteModalVisible = true;
    }

    deleteOrganization() {
        if (this.selectedOrg) {
            this.organizationService.deleteOrganization(this.selectedOrg.id).subscribe({
                next: () => {
                    this.deleteModalVisible = false;
                    this.loadOrganizations();
                    this.toastStatus = "success";
                    this.toastMessage = "Organization deleted successfully";
                    this.toggleToast();
                },
                error: (error) => {
                    this.toastStatus = "danger";
                    this.toastMessage = "Failed to delete organization";
                    this.toggleToast();
                }
            });
        }
    }

    viewOrganizationDetails(org: any) {
        this.selectedOrg = org;

        // Load teams and users for the selected organization
        this.organizationService.getOrganizationTeams(org.id).subscribe({
            next: (teams) => {
                this.selectedOrgTeams = teams;
            },
            error: (error) => {
                console.error("Failed to load teams:", error);
            }
        });

        this.organizationService.getOrganizationUsers(org.id).subscribe({
            next: (users) => {
                this.selectedOrgUsers = users;
            },
            error: (error) => {
                console.error("Failed to load users:", error);
            }
        });

        this.detailsModalVisible = true;
    }

    // Helper methods for organization display
    getPlanBadgeColor(planType: string): string {
        switch (planType) {
            case 'FREE': return 'secondary';
            case 'SMALL_COMPANY': return 'primary';
            case 'ENTERPRISE': return 'success';
            default: return 'info';
        }
    }

    getPlanTeamLimit(planType: string): number {
        switch (planType) {
            case 'FREE': return 1;
            case 'SMALL_COMPANY': return 5;
            case 'ENTERPRISE': return 999999;
            default: return 0;
        }
    }

    getPlanRepoLimit(planType: string): number {
        switch (planType) {
            case 'FREE': return 5;
            case 'SMALL_COMPANY': return 10;
            case 'ENTERPRISE': return 999999;
            default: return 0;
        }
    }

    // Run Mode management
    changeRunMode(mode: string) {
        this.appRunMode = mode;
    }

    saveRunMode() {
        this.appConfigService.setRunMode(this.appRunMode).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = "Application run mode updated successfully";
                this.toggleToast();
            },
            error: (error) => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to update run mode";
                this.toggleToast();
            }
        });
    }

    private applyLlmSources(incoming: any[] | undefined) {
        const bySource = new Map((incoming || []).map(row => [row.source, row]));
        this.llmSources = this.llmSources.map(section => {
            const row = bySource.get(section.source);
            if (!row) {
                return { ...section, enabled: false, apiUrl: '', apiKey: '', model: '', sendRawValue: false };
            }
            return {
                ...section,
                enabled: !!row.enabled,
                apiUrl: row.apiUrl || '',
                apiKey: row.apiKeyConfigured ? '************' : '',
                model: row.model || '',
                contextWindow: row.contextWindow || 8192,
                scanConcurrency: row.scanConcurrency || 2,
                batchTimeoutMinutes: row.batchTimeoutMinutes || 30,
                severities: Array.isArray(row.severities) && row.severities.length
                    ? row.severities
                    : [...this.defaultLlmSeverities],
                reasoningEffort: row.reasoningEffort ?? 'medium',
                disableThinking: row.disableThinking ?? true,
                sendRawValue: !!row.sendRawValue
            };
        });
    }

    isLlmSeveritySelected(section: { severities: string[] }, severity: string): boolean {
        return section.severities?.includes(severity) ?? false;
    }

    toggleLlmSeverity(section: { severities: string[] }, severity: string, event: Event): void {
        const checked = (event.target as HTMLInputElement).checked;
        const selected = new Set(section.severities || []);
        if (checked) {
            selected.add(severity);
        } else {
            selected.delete(severity);
        }
        section.severities = this.llmSeverityOptions
            .map(option => option.id)
            .filter(id => selected.has(id));
    }

    saveOtherConfigurationSettings() {
        this.settingsService.changeOtherConfig({
            geminiApiKey: this.geminiApiKey
        }).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = "Application configuration updated successfully";
                this.toggleToast();
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to update";
                this.toggleToast();
            }
        });
    }

    saveLlmConfiguration() {
        this.settingsService.changeLlmConfig(this.llmSources.map(section => ({
                source: section.source,
                enabled: section.enabled,
                apiUrl: section.apiUrl,
                apiKey: section.apiKey,
                model: section.model,
                contextWindow: section.contextWindow,
                scanConcurrency: section.scanConcurrency,
                batchTimeoutMinutes: section.batchTimeoutMinutes,
                severities: section.severities,
                reasoningEffort: section.reasoningEffort,
                disableThinking: section.disableThinking,
                sendRawValue: section.sendRawValue
            }))
        ).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = "LLM configuration updated successfully";
                this.toggleToast();
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to update LLM configuration";
                this.toggleToast();
            }
        });
    }

    llmConnectivityTesting: Record<string, boolean> = {};

    testLlmConnectivity(section: {
        source: string;
        apiUrl: string;
        apiKey: string;
        model: string;
        contextWindow: number;
        scanConcurrency: number;
        batchTimeoutMinutes: number;
        severities: string[];
        reasoningEffort: string;
        disableThinking: boolean;
        sendRawValue: boolean;
        enabled: boolean;
    }) {
        this.llmConnectivityTesting[section.source] = true;
        this.settingsService.testLlmConnectivity({
            source: section.source,
            enabled: section.enabled,
            apiUrl: section.apiUrl,
            apiKey: section.apiKey,
            model: section.model,
            contextWindow: section.contextWindow,
            scanConcurrency: section.scanConcurrency,
            batchTimeoutMinutes: section.batchTimeoutMinutes,
            severities: section.severities,
            reasoningEffort: section.reasoningEffort,
            disableThinking: section.disableThinking,
            sendRawValue: section.sendRawValue
        }).subscribe({
            next: (result) => {
                this.llmConnectivityTesting[section.source] = false;
                this.toastStatus = result?.ok ? "success" : "danger";
                const timing = result?.elapsedMs != null ? ` (${result.elapsedMs} ms)` : "";
                this.toastMessage = (result?.message || (result?.ok ? "LLM connection successful" : "LLM connection failed")) + timing;
                this.toggleToast();
            },
            error: (error) => {
                this.llmConnectivityTesting[section.source] = false;
                const body = error?.error;
                const message = body?.message || error?.message || "LLM connection failed";
                const timing = body?.elapsedMs != null ? ` (${body.elapsedMs} ms)` : "";
                this.toastStatus = "danger";
                this.toastMessage = message + timing;
                this.toggleToast();
            }
        });
    }

    loadRepositoriesForTokenUpdate() {
        this.repoTokenLoading = true;
        this.repoService.getRepos().subscribe({
            next: (repos: AdminRepoTokenRow[]) => {
                this.repoTokenRows = repos ?? [];
                this.applyRepoTokenFilter();
                this.repoTokenLoading = false;
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to load repositories for token update";
                this.toggleToast();
                this.repoTokenLoading = false;
            }
        });
    }

    onRepoTokenSearchChange(value: string) {
        this.repoTokenSearchTerm = value;
        this.applyRepoTokenFilter();
    }

    applyRepoTokenFilter() {
        const term = (this.repoTokenSearchTerm || '').trim().toLowerCase();
        if (!term) {
            this.filteredRepoTokenRows = [...this.repoTokenRows];
            return;
        }

        this.filteredRepoTokenRows = this.repoTokenRows.filter((repo) => {
            return (repo.repo_url || '').toLowerCase().includes(term)
                || (repo.target || '').toLowerCase().includes(term)
                || (repo.team || '').toLowerCase().includes(term);
        });
    }

    isRepoTokenSelected(repoId: number): boolean {
        return this.selectedRepoTokenIds.includes(repoId);
    }

    toggleRepoTokenSelection(repoId: number, checked: boolean) {
        if (checked) {
            if (!this.selectedRepoTokenIds.includes(repoId)) {
                this.selectedRepoTokenIds = [...this.selectedRepoTokenIds, repoId];
            }
            return;
        }
        this.selectedRepoTokenIds = this.selectedRepoTokenIds.filter((id) => id !== repoId);
    }

    areAllVisibleReposSelected(): boolean {
        if (!this.filteredRepoTokenRows.length) {
            return false;
        }
        return this.filteredRepoTokenRows.every((repo) => this.selectedRepoTokenIds.includes(repo.id));
    }

    toggleSelectAllVisible(checked: boolean) {
        const visibleIds = this.filteredRepoTokenRows.map((repo) => repo.id);
        if (checked) {
            const merged = new Set([...this.selectedRepoTokenIds, ...visibleIds]);
            this.selectedRepoTokenIds = Array.from(merged);
            return;
        }
        this.selectedRepoTokenIds = this.selectedRepoTokenIds.filter((id) => !visibleIds.includes(id));
    }

    saveRepoTokenForSelected() {
        if (!this.selectedRepoTokenIds.length) {
            this.toastStatus = "danger";
            this.toastMessage = "Select at least one repository";
            this.toggleToast();
            return;
        }
        if (!this.repoTokenValue || !this.repoTokenValue.trim()) {
            this.toastStatus = "danger";
            this.toastMessage = "Token cannot be empty";
            this.toggleToast();
            return;
        }

        this.repoTokenSaving = true;
        this.repoService.changeAccessTokenForRepos(this.selectedRepoTokenIds, this.repoTokenValue).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = "Token updated for selected repositories";
                this.toggleToast();
                this.repoTokenValue = '';
                this.selectedRepoTokenIds = [];
                this.repoTokenSaving = false;
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to update token for selected repositories";
                this.toggleToast();
                this.repoTokenSaving = false;
            }
        });
    }

    openDeleteReposModal() {
        if (!this.selectedRepoTokenIds.length) {
            this.toastStatus = "danger";
            this.toastMessage = "Select at least one repository";
            this.toggleToast();
            return;
        }
        this.deleteReposConfirmationText = '';
        this.deleteReposModalVisible = true;
    }

    closeDeleteReposModal() {
        this.deleteReposModalVisible = false;
        this.deleteReposConfirmationText = '';
    }

    deleteSelectedRepos() {
        if (this.deleteReposConfirmationText !== 'accept' || !this.selectedRepoTokenIds.length) {
            return;
        }
        const ids = [...this.selectedRepoTokenIds];
        this.repoDeleting = true;
        this.repoService.deleteRepos(ids).subscribe({
            next: () => {
                this.toastStatus = "success";
                this.toastMessage = ids.length === 1
                    ? "Repository deleted"
                    : `Deleted ${ids.length} repositories`;
                this.toggleToast();
                this.selectedRepoTokenIds = [];
                this.repoDeleting = false;
                this.closeDeleteReposModal();
                this.loadRepositoriesForTokenUpdate();
            },
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to delete selected repositories";
                this.toggleToast();
                this.repoDeleting = false;
            }
        });
    }

    checkInactiveTokens() {
        this.inactiveTokenChecking = true;
        this.repoService.startInactiveTokenCheck().subscribe({
            next: (status) => this.applyInactiveTokenCheckStatus(status),
            error: () => {
                this.toastStatus = "danger";
                this.toastMessage = "Failed to start repository access token check";
                this.toggleToast();
                this.inactiveTokenChecking = false;
            }
        });
    }

    get inactiveTokenProgressPercent(): number {
        const status = this.inactiveTokenCheckStatus;
        if (!status || status.totalRepositories === 0) {
            return 0;
        }
        return Math.round(status.checkedRepositories * 100 / status.totalRepositories);
    }

    private loadInactiveTokenCheckStatus() {
        this.repoService.getInactiveTokenCheckStatus().subscribe({
            next: (status) => this.applyInactiveTokenCheckStatus(status),
            error: () => {}
        });
    }

    private applyInactiveTokenCheckStatus(status: InactiveTokenCheckStatus) {
        const wasChecking = this.inactiveTokenChecking;
        this.inactiveTokenCheckStatus = status;
        if (status.state === 'RUNNING') {
            this.inactiveTokenChecking = true;
            this.scheduleInactiveTokenStatusPoll();
            return;
        }
        this.inactiveTokenChecking = false;
        if (status.state === 'DONE') {
            this.inactiveTokenReport = status.report;
        } else if (status.state === 'FAILED' && wasChecking) {
            this.toastStatus = "danger";
            this.toastMessage = "Failed to check repository access tokens";
            this.toggleToast();
        }
    }

    private scheduleInactiveTokenStatusPoll() {
        this.inactiveTokenPollSubscription?.unsubscribe();
        this.inactiveTokenPollSubscription = timer(INACTIVE_TOKEN_POLL_INTERVAL_MS)
            .pipe(switchMap(() => this.repoService.getInactiveTokenCheckStatus()))
            .subscribe({
                next: (status) => this.applyInactiveTokenCheckStatus(status),
                error: () => {
                    this.toastStatus = "danger";
                    this.toastMessage = "Lost connection while checking access tokens. The check continues on the server - reopen this page to see the result.";
                    this.toggleToast();
                    this.inactiveTokenChecking = false;
                }
            });
    }

    getInactiveTokenStatusLabel(status: InactiveTokenStatus): string {
        switch (status) {
            case 'UNAUTHORIZED': return 'Unauthorized / Inactive';
            case 'NOT_FOUND': return 'Repository not found / no access';
            default: return 'Could not verify';
        }
    }

    getInactiveTokenStatusColor(status: InactiveTokenStatus): string {
        switch (status) {
            case 'UNAUTHORIZED': return 'danger';
            case 'NOT_FOUND': return 'warning';
            default: return 'secondary';
        }
    }
}
