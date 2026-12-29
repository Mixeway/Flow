import { Component, EventEmitter, Input, Output, OnDestroy } from '@angular/core';
import {
    BadgeComponent,
    ButtonCloseDirective,
    ButtonDirective,
    CardBodyComponent,
    CardComponent,
    CardFooterComponent,
    CardHeaderComponent,
    ColComponent,
    FormControlDirective,
    ModalBodyComponent,
    ModalComponent,
    ModalFooterComponent,
    ModalHeaderComponent,
    ModalTitleDirective,
    ProgressBarComponent,
    ProgressComponent,
    RowComponent,
    SpinnerComponent,
    TooltipDirective,
} from '@coreui/angular';
import { IconDirective } from '@coreui/icons-angular';
import { DatePipe, NgClass, NgFor, NgIf, NgTemplateOutlet } from '@angular/common';
import {FormsModule} from "@angular/forms";
import {RepoService, SastLlmProgressView} from "../../../service/RepoService";
import { RepositoryRow } from '../../../model/repository-list.models';
import { BarPart, SegmentedBarComponent } from '../../statistics/components/segmented-bar.component';
import { currentTheme, onThemeChange, StatsTheme } from '../../statistics/stats-theme';
import { formatCount, formatDate, formatDays } from '../../statistics/stats-format';

/** What the numbers under the header lead to in the findings list. */
export type RepositoryFocus = 'open' | 'breached' | 'exploitable';

const SCANNERS: { key: keyof RepositoryRow['scanners']; label: string }[] = [
  { key: 'sast', label: 'SAST' }, { key: 'sca', label: 'SCA' }, { key: 'iac', label: 'IaC' },
  { key: 'secrets', label: 'Secrets' }, { key: 'gitlab', label: 'GitLab' }, { key: 'dast', label: 'DAST' }
];

@Component({
  selector: 'app-repository-info',
  standalone: true,
    imports: [
        RowComponent,
        ColComponent,
        CardComponent,
        CardBodyComponent,
        CardFooterComponent,
        ButtonDirective,
        IconDirective,
        SpinnerComponent,
        ProgressBarComponent,
        ProgressComponent,
        NgIf,
        NgFor,
        NgClass,
        NgTemplateOutlet,
        TooltipDirective,
        CardHeaderComponent,
        DatePipe,
        SegmentedBarComponent,
        ModalComponent,
        ModalHeaderComponent,
        ModalBodyComponent,
        FormControlDirective,
        FormsModule,
        ButtonCloseDirective,
        ModalTitleDirective,
        ModalFooterComponent,
    ],
  templateUrl: './repository-info.component.html',
  styleUrls: ['./repository-info.component.scss']
})
export class RepositoryInfoComponent implements OnDestroy {
  @Input() repoData: any;
  @Input() scanRunning: boolean = false;
  @Input() llmProgress: SastLlmProgressView | null = null;
  @Input() secretsLlmProgress: SastLlmProgressView | null = null;
  @Input() userRole: string = 'USER';
  @Input() topLanguages: { name: string; value: number; color: string }[] = [];
  /** The repository as the dashboard lists it: open findings of the default branch, SLA, exploitability, scanners. */
  @Input() summary: RepositoryRow | null = null;
  /** Mean days to fix, from the statistics. */
  @Input() mttrDays: number | null = null;
  /** A number under the header was clicked: show those findings. */
  @Output() focus = new EventEmitter<RepositoryFocus>();

  readonly scanners = SCANNERS;
  theme: StatsTheme = currentTheme();
  private readonly stopThemeWatch = onThemeChange(() => this.theme = currentTheme());

    renameModalVisible = false;
    renameSaving = false;
    renameError: string | null = null;
    renameForm = { name: '' };
    tokenModalVisible = false;
    tokenSaving = false;
    tokenError: string | null = null;
    tokenForm = { accessToken: '' };

    scanDropdownOpen = false;
    manageDropdownOpen = false;
    branchScanModalVisible = false;
    loadingBranches = false;
    availableBranches: string[] = [];
    selectedBranch = '';
    branchLoadError: string | null = null;

    sbomModalVisible = false;
    sbomBranch = '';
    sbomError: string | null = null;
    sbomFile: File | null = null;
    sbomAvailableBranches: string[] = [];

  @Output() runScanEvent = new EventEmitter<void>();
  @Output() runScanBranchEvent = new EventEmitter<string>();
  @Output() uploadSbomScanEvent = new EventEmitter<{ file: File; branch?: string }>();
  @Output() evaluateLlmEvent = new EventEmitter<'SAST' | 'SECRETS'>();
  @Output() openChangeTeamModalEvent = new EventEmitter<void>();
  @Output() deleteRepoEvent = new EventEmitter<void>();
  @Output() accessTokenChangedEvent = new EventEmitter<void>();

  llmPercent(progress: SastLlmProgressView): number {
    if (progress.total <= 0) {
      return 0;
    }
    return Math.min(100, Math.round((progress.analyzed / progress.total) * 100));
  }

  llmCounting(progress: SastLlmProgressView): boolean {
    return progress.phase === 'ANALYZING' && progress.total > 0;
  }

  /** @param analysis what the bar calls itself, e.g. "AI analysis". */
  llmProgressLabel(progress: SastLlmProgressView, analysis: string): string {
    if (this.llmCounting(progress)) {
      return `${analysis} ${progress.analyzed} / ${progress.total}`;
    }
    if (progress.phase === 'QUEUED') {
      return `${analysis} queued…`;
    }
    return `Preparing ${analysis}…`;
  }

  ngOnDestroy(): void {
    this.stopThemeWatch();
  }

  get severityParts(): BarPart[] {
    const row = this.summary;
    const color = this.theme.severity;
    return [
      { label: 'Critical', value: row?.critical ?? 0, color: color.CRITICAL },
      { label: 'High', value: row?.high ?? 0, color: color.HIGH },
      { label: 'Medium', value: row?.medium ?? 0, color: color.MEDIUM },
      { label: 'Low and info', value: row?.low ?? 0, color: color.LOW }
    ];
  }

  count(value: number | null | undefined): string {
    return formatCount(value);
  }

  days(value: number | null): string {
    return formatDays(value);
  }

  get lastScanLabel(): string {
    const days = this.summary?.daysSinceLastScan;
    if (!this.summary?.lastScan || days == null) {
      return 'Never';
    }
    return days === 0 ? 'Today' : days === 1 ? 'Yesterday' : `${days} days ago`;
  }

  get lastScanTitle(): string {
    return this.summary?.lastScan ? `Last scan ${formatDate(this.summary.lastScan)}` : 'Never scanned';
  }

  get stale(): boolean {
    const days = this.summary?.daysSinceLastScan;
    return !this.summary?.lastScan || days == null || days > 7;
  }

  get scansSummary(): string {
    const words: Record<string, string> = {
      SUCCESS: 'no high findings', WARNING: 'high findings', DANGER: 'critical findings',
      NOT_PERFORMED: 'not run', RUNNING: 'running'
    };
    return SCANNERS.map(s => `${s.label}: ${words[this.summary?.scanners[s.key] ?? 'NOT_PERFORMED'] ?? 'not run'}`).join(', ');
  }

  scanClass(key: keyof RepositoryRow['scanners']): string {
    return 'scan-' + (this.summary?.scanners[key] ?? 'NOT_PERFORMED').toLowerCase();
  }

  runScan(): void {
    this.scanDropdownOpen = false;
    this.runScanEvent.emit();
  }

  evaluateWithLlm(source: 'SAST' | 'SECRETS'): void {
    this.scanDropdownOpen = false;
    this.evaluateLlmEvent.emit(source);
  }

  toggleScanDropdown(): void {
    this.scanDropdownOpen = !this.scanDropdownOpen;
    if (this.scanDropdownOpen) {
      this.manageDropdownOpen = false;
    }
  }

  toggleManageDropdown(): void {
    this.manageDropdownOpen = !this.manageDropdownOpen;
    if (this.manageDropdownOpen) {
      this.scanDropdownOpen = false;
    }
  }

  openBranchScanModal(): void {
    this.scanDropdownOpen = false;
    this.branchScanModalVisible = true;
    this.selectedBranch = '';
    this.branchLoadError = null;
    this.availableBranches = [];
    this.loadingBranches = true;
    const id = this.repoData?.id;
    if (!id) return;
    this.codeService.getRemoteBranches(id).subscribe({
      next: (branches) => {
        this.availableBranches = branches;
        this.loadingBranches = false;
      },
      error: () => {
        this.branchLoadError = 'Failed to load branches.';
        this.loadingBranches = false;
      }
    });
  }

  confirmBranchScan(): void {
    if (!this.selectedBranch) return;
    this.branchScanModalVisible = false;
    this.runScanBranchEvent.emit(this.selectedBranch);
  }

  openSbomUploadModal(): void {
    this.scanDropdownOpen = false;
    this.sbomModalVisible = true;
    this.sbomError = null;
    this.sbomFile = null;
    this.sbomAvailableBranches = this.getDbBranchNames();
    this.sbomBranch = this.repoData?.defaultBranch?.name ?? '';
    if (!this.sbomAvailableBranches.includes(this.sbomBranch)) {
      this.sbomBranch = this.sbomAvailableBranches[0] ?? '';
    }
  }

  onSbomFileChange(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0] ?? null;
    this.sbomFile = file;
    this.sbomError = null;
  }

  confirmSbomUpload(): void {
    if (!this.sbomFile) {
      this.sbomError = 'Choose a JSON SBOM file.';
      return;
    }
    const name = this.sbomFile.name.toLowerCase();
    if (!name.endsWith('.json')) {
      this.sbomError = 'File must be JSON (e.g. CycloneDX .json).';
      return;
    }
    const branch = (this.sbomBranch || '').trim();
    this.sbomModalVisible = false;
    this.uploadSbomScanEvent.emit({
      file: this.sbomFile,
      branch: branch.length > 0 ? branch : undefined,
    });
  }

  private getDbBranchNames(): string[] {
    const names = new Set<string>();
    const defaultBranchName = this.repoData?.defaultBranch?.name;
    if (defaultBranchName) {
      names.add(defaultBranchName);
    }

    const branches = this.repoData?.branches ?? [];
    for (const branch of branches) {
      const branchName = branch?.name;
      if (branchName) {
        names.add(branchName);
      }
    }

    return Array.from(names).sort((a, b) => a.localeCompare(b));
  }

    constructor(private codeService: RepoService) {}


    openChangeTeamModal(): void {
    this.manageDropdownOpen = false;
    this.openChangeTeamModalEvent.emit();
  }

    openRenameModal() {
        this.manageDropdownOpen = false;
        this.renameError = null;
        this.renameForm.name = this.repoData?.name ?? '';
        this.renameModalVisible = true;
    }
    openTokenModal() {
        this.manageDropdownOpen = false;
        this.tokenError = null;
        this.tokenForm.accessToken = '';
        this.tokenModalVisible = true;
    }
    requestDeleteRepo(): void {
        this.manageDropdownOpen = false;
        this.deleteRepoEvent.emit();
    }
    confirmRename() {
        const id = this.repoData?.id;
        if (!id) return;

        const trimmed = (this.renameForm.name || '').trim();
        if (!trimmed) {
            this.renameError = 'Name cannot be empty.';
            return;
        }

        // Optional client-side check mirroring backend
        const ok = /^[\p{L}\p{N} _.\-\/]{1,200}$/u.test(trimmed);
        if (!ok) {
            this.renameError = 'Invalid name. Allowed: letters, digits, space, _ . -';
            return;
        }

        this.renameSaving = true;
        this.codeService.rename(id, trimmed).subscribe({
            next: () => {
                if (this.repoData) this.repoData.name = trimmed; // optimistic UI update
                this.renameSaving = false;
                this.renameModalVisible = false;
            },
            error: (err) => {
                this.renameSaving = false;
                this.renameError = err?.error?.message || 'Rename failed.';
            }
        });
    }
    confirmTokenChange() {
        const id = this.repoData?.id;
        if (!id) return;

        if (this.tokenSaving) return;

        const trimmed = (this.tokenForm.accessToken || '').trim();
        if (!trimmed) {
            this.tokenError = 'Access token cannot be empty.';
            return;
        }

        this.tokenError = null;
        this.tokenSaving = true;
        this.codeService.changeAccessToken(id, trimmed).subscribe({
            next: () => {
                this.tokenSaving = false;
                this.tokenModalVisible = false;
                this.tokenForm.accessToken = '';
                this.accessTokenChangedEvent.emit();
            },
            error: (err) => {
                this.tokenSaving = false;
                // The backend answers with { status: "<reason>" } when the token fails its test.
                this.tokenError = err?.error?.status || err?.error?.message || 'Token update failed.';
            }
        });
    }
}