import { Component, EventEmitter, Input, OnDestroy, Output } from '@angular/core';
import { NgClass, NgFor, NgIf } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import {
  ButtonCloseDirective, ButtonDirective, ModalBodyComponent, ModalComponent, ModalFooterComponent, ModalHeaderComponent,
  ModalTitleDirective, SpinnerComponent
} from '@coreui/angular';
import { concatMap, from, interval, Subscription, switchMap, takeWhile } from 'rxjs';
import {
  DiscoverResponse, GitProvider, ImportItem, ImportResult, RemoteRepository, SavedProvider
} from '../../../model/repository-import.models';
import { RepositoryRow } from '../../../model/repository-list.models';
import { Criticality } from '../../../model/stats-v2.models';
import { RepositoryImportService } from '../../../service/RepositoryImportService';
import { RepositoryListService } from '../../../service/RepositoryListService';
import { TeamService } from '../../../service/TeamService';
import { DashboardService } from '../../../service/DashboardService';

type Step = 1 | 2 | 3 | 4;

/** Where an added repository stands: being added, then waiting for, running and finishing its first scan. */
type ProgressState = 'waiting' | 'adding' | 'exists' | 'failed' | 'queued' | 'scanning' | 'scanned';

interface ProgressRow {
  item: ImportItem;
  state: ProgressState;
  message: string | null;
  repositoryId: number | null;
}

const PROVIDERS: { key: GitProvider; label: string }[] = [
  { key: 'GITLAB', label: 'GitLab' },
  { key: 'GITHUB', label: 'GitHub' },
  { key: 'GITEA', label: 'Gitea' },
  { key: 'BITBUCKET', label: 'Bitbucket' }
];

/** Repositories sent per import request; small, so that the progress moves as they are added. */
const BATCH = 5;
const POLL_MS = 5000;
/** How long the wizard follows the first scans before leaving them to the repository list. */
const POLL_LIMIT_MS = 20 * 60 * 1000;

/**
 * One way to add repositories, in four steps: where they are (a URL and a token, or a saved connection), which of
 * them, to which team, and then each one being added and scanned for the first time. Closing the wizard while it
 * works hides it; the work goes on and {@link progress} tells the dashboard how far it is.
 */
@Component({
  selector: 'app-add-repositories-wizard',
  standalone: true,
  imports: [NgIf, NgFor, NgClass, FormsModule, RouterLink, ModalComponent, ModalHeaderComponent, ModalTitleDirective,
    ModalBodyComponent, ModalFooterComponent, ButtonDirective, ButtonCloseDirective, SpinnerComponent],
  templateUrl: './add-repositories-wizard.component.html'
})
export class AddRepositoriesWizardComponent implements OnDestroy {
  @Input() visible = false;
  @Input() isAdmin = false;
  /** Teams can be created here, unless the plan does not allow more. */
  @Input() canCreateTeam = true;
  @Output() visibleChange = new EventEmitter<boolean>();
  /** Repositories were added; their ids. */
  @Output() added = new EventEmitter<number[]>();
  /** A line on how far the work is while the wizard is hidden, or null when there is none. */
  @Output() progress = new EventEmitter<string | null>();

  readonly providers = PROVIDERS;
  readonly steps: { step: Step; label: string }[] = [
    { step: 1, label: 'Source' }, { step: 2, label: 'Repositories' }, { step: 3, label: 'Team' }, { step: 4, label: 'Add and scan' }
  ];
  readonly criticalities: { key: Criticality; label: string; hint: string }[] = [
    { key: 'HIGH', label: 'High', hint: 'Business-critical: its findings weigh double in risk' },
    { key: 'NORMAL', label: 'Normal', hint: 'Most repositories' },
    { key: 'LOW', label: 'Low', hint: 'Experiments and internal tools: half the weight' }
  ];

  step: Step = 1;

  // 1. Source
  sourceMode: 'url' | 'saved' = 'url';
  url = '';
  token = '';
  provider: GitProvider | null = null;
  savedProviders: SavedProvider[] = [];
  savedProvider: SavedProvider | null = null;
  checking = false;
  sourceError: string | null = null;
  askProvider = false;
  discovered: DiscoverResponse | null = null;

  // 2. Repositories
  search = '';
  showArchived = false;
  selected = new Set<number>();

  // 3. Team
  teams: { id: number; name: string }[] = [];
  teamId: number | null = null;
  newTeamName = '';
  addingTeam = false;
  creatingTeam = false;
  teamError: string | null = null;
  criticality: Criticality = 'NORMAL';
  keepSynced = false;

  // 4. Add and scan
  rows: ProgressRow[] = [];
  importing = false;
  following = false;
  finishedAt: number | null = null;
  private work = new Subscription();

  constructor(private importService: RepositoryImportService, private listService: RepositoryListService,
              private teamService: TeamService, private dashboardService: DashboardService) {}

  ngOnDestroy(): void {
    this.work.unsubscribe();
  }

  /** Opens the wizard afresh, unless it is still adding or scanning the previous batch. */
  open(): void {
    if (!this.busy && this.step === 4) {
      this.reset();
    }
    if (this.step === 1) {
      this.loadSavedProviders();
    }
    this.setVisible(true);
  }

  close(): void {
    this.setVisible(false);
    if (!this.busy && this.step === 4) {
      this.reset();
    } else {
      this.reportProgress();
    }
  }

  setVisible(visible: boolean): void {
    if (visible !== this.visible) {
      this.visible = visible;
      this.visibleChange.emit(visible);
    }
    if (!visible) {
      this.reportProgress();
    } else {
      this.progress.emit(null);
    }
  }

  get busy(): boolean {
    return this.importing || this.following;
  }

  // --- 1. Source ------------------------------------------------------------------------------------------------

  /** The provider the address suggests, before asking the server. */
  get guessedProvider(): GitProvider | null {
    const host = this.host(this.url);
    if (!host) {
      return null;
    }
    if (host.includes('gitlab')) return 'GITLAB';
    if (host.includes('github')) return 'GITHUB';
    if (host.includes('bitbucket')) return 'BITBUCKET';
    if (host.includes('gitea') || host.includes('codeberg') || host.includes('forgejo')) return 'GITEA';
    return null;
  }

  get effectiveProvider(): GitProvider | null {
    return this.sourceMode === 'saved' ? this.savedProvider?.providerType ?? null
      : this.provider ?? this.discovered?.provider ?? this.guessedProvider;
  }

  /** The address points at one repository rather than at the provider. */
  get looksLikeRepository(): boolean {
    try {
      const path = new URL(this.url.trim()).pathname.replace(/\.git$/, '').split('/').filter(Boolean);
      return path.length >= 2;
    } catch {
      return false;
    }
  }

  get canCheck(): boolean {
    return !this.checking && (this.sourceMode === 'saved' ? !!this.savedProvider
      : /^https?:\/\/[^/\s]+/i.test(this.url.trim()) && !!this.token.trim());
  }

  check(): void {
    if (!this.canCheck) {
      return;
    }
    this.checking = true;
    this.sourceError = null;
    this.discovered = null;
    const saved = this.sourceMode === 'saved';
    this.importService.discover({
      provider: saved ? null : this.provider,
      url: saved ? null : this.url.trim(),
      token: saved ? null : this.token.trim(),
      providerId: saved ? this.savedProvider!.id : null
    }).subscribe({
      next: response => {
        this.checking = false;
        this.discovered = response;
        this.askProvider = response.status === 'PROVIDER_UNKNOWN';
        this.sourceError = this.discoverMessage(response);
        if (response.status === 'OK') {
          this.selected = new Set(response.pasted !== null ? [response.pasted] : []);
          this.search = '';
          this.loadTeams();
          this.step = response.pasted !== null ? 3 : 2;
        }
      },
      error: error => {
        this.checking = false;
        this.sourceError = error.status === 403 || error.status === 404
          ? 'Your account cannot add repositories here. A team manager or an administrator can.'
          : 'Flow could not check this source. Try again in a moment.';
      }
    });
  }

  private discoverMessage(response: DiscoverResponse): string | null {
    const name = this.providerLabel(response.provider);
    switch (response.status) {
      case 'OK': return null;
      case 'PROVIDER_UNKNOWN': return 'Flow could not tell which provider this is. Choose it and check again.';
      case 'TOKEN_REJECTED': return `${name} rejected this token. Check that it is valid and can read repositories.`;
      case 'REPOSITORY_NOT_FOUND': return `The token works, but cannot read this repository. It can read ${this.count(response.repositories.length)} others.`;
      case 'UNREACHABLE': return `Flow could not reach ${response.instanceUrl ?? 'this address'}. Check the address and that Flow can connect to it.`;
      case 'INVALID_URL': return 'Enter an address that starts with http:// or https://.';
    }
  }

  /** After a pasted repository was not found, the repositories the token can read are still worth showing. */
  browseInstead(): void {
    if (this.discovered?.repositories.length) {
      this.selected.clear();
      this.sourceError = null;
      this.loadTeams();
      this.step = 2;
    }
  }

  /** Where to create a token for the provider, with the scopes filled in where the provider allows it. */
  get tokenLink(): string | null {
    const origin = this.origin(this.url);
    switch (this.effectiveProvider) {
      case 'GITLAB': return origin ? `${origin}/-/user_settings/personal_access_tokens?name=Mixeway%20Flow&scopes=read_api,read_repository` : null;
      case 'GITHUB': return `${origin && !origin.includes('github.com') ? origin : 'https://github.com'}/settings/tokens/new?description=Mixeway%20Flow&scopes=repo`;
      case 'GITEA': return origin ? `${origin}/user/settings/applications` : null;
      case 'BITBUCKET': return origin?.includes('bitbucket.org') ? 'https://bitbucket.org/account/settings/app-passwords/' : null;
      default: return null;
    }
  }

  get tokenHint(): string {
    switch (this.effectiveProvider) {
      case 'GITLAB': return 'A personal, group or project access token with read_api and read_repository.';
      case 'GITHUB': return 'A token with the repo scope, or a fine-grained token that can read contents and metadata.';
      case 'GITEA': return 'An access token that can read repositories.';
      case 'BITBUCKET': return 'An HTTP access token (Server, Data Center) or an app password as username:app_password (Cloud).';
      default: return 'A personal access token that can read the repositories.';
    }
  }

  private loadSavedProviders(): void {
    if (!this.isAdmin) {
      return;
    }
    this.dashboardService.getRepositoryProviders().subscribe({
      next: providers => this.savedProviders = providers ?? [],
      error: () => this.savedProviders = []
    });
  }

  // --- 2. Repositories ------------------------------------------------------------------------------------------

  get available(): RemoteRepository[] {
    return this.discovered?.repositories ?? [];
  }

  get visibleRepositories(): RemoteRepository[] {
    const term = this.search.trim().toLowerCase();
    return this.available.filter(repo => (this.showArchived || !repo.archived || this.selected.has(repo.remoteId))
      && (!term || repo.path.toLowerCase().includes(term)));
  }

  get selectableVisible(): RemoteRepository[] {
    return this.visibleRepositories.filter(repo => !repo.alreadyAdded);
  }

  get allVisibleSelected(): boolean {
    const selectable = this.selectableVisible;
    return selectable.length > 0 && selectable.every(repo => this.selected.has(repo.remoteId));
  }

  get archivedCount(): number {
    return this.available.filter(repo => repo.archived).length;
  }

  get addedCount(): number {
    return this.available.filter(repo => repo.alreadyAdded).length;
  }

  toggle(repo: RemoteRepository): void {
    if (repo.alreadyAdded) {
      return;
    }
    this.selected.has(repo.remoteId) ? this.selected.delete(repo.remoteId) : this.selected.add(repo.remoteId);
  }

  toggleVisible(): void {
    const select = !this.allVisibleSelected;
    this.selectableVisible.forEach(repo => select ? this.selected.add(repo.remoteId) : this.selected.delete(repo.remoteId));
  }

  get chosen(): RemoteRepository[] {
    return this.available.filter(repo => this.selected.has(repo.remoteId));
  }

  trackRepo(_: number, repo: RemoteRepository): number {
    return repo.remoteId;
  }

  // --- 3. Team --------------------------------------------------------------------------------------------------

  private loadTeams(selectName?: string): void {
    this.teamService.get().subscribe({
      next: teams => {
        this.teams = (teams ?? []).map((team: any) => ({ id: team.id, name: team.name }))
          .sort((a: { name: string }, b: { name: string }) => a.name.localeCompare(b.name));
        const named = selectName ? this.teams.find(team => team.name === selectName) : undefined;
        if (named) {
          this.teamId = named.id;
        } else if (this.teamId === null && this.teams.length === 1) {
          this.teamId = this.teams[0].id;
        }
      },
      error: () => this.teams = []
    });
  }

  createTeam(): void {
    const name = this.newTeamName.trim();
    if (!name || this.creatingTeam) {
      return;
    }
    this.creatingTeam = true;
    this.teamError = null;
    this.teamService.create({ name, remoteIdentifier: '' } as any).subscribe({
      next: () => {
        this.creatingTeam = false;
        this.addingTeam = false;
        this.newTeamName = '';
        this.loadTeams(name);
      },
      error: () => {
        this.creatingTeam = false;
        this.teamError = 'The team could not be created. A team with this name may already exist.';
      }
    });
  }

  get teamName(): string {
    return this.teams.find(team => team.id === this.teamId)?.name ?? '';
  }

  /** Saving the URL and token as a connection that adds new repositories by itself; administrators only. */
  get canKeepSynced(): boolean {
    return this.isAdmin && this.sourceMode === 'url' && !this.discovered?.pasted;
  }

  // --- 4. Add and scan ------------------------------------------------------------------------------------------

  start(): void {
    if (!this.discovered?.provider || this.teamId === null || !this.chosen.length || this.busy) {
      return;
    }
    const saved = this.sourceMode === 'saved';
    const items: ImportItem[] = this.chosen.map(repo => ({ remoteId: repo.remoteId, path: repo.path, webUrl: repo.webUrl }));
    this.rows = items.map(item => ({ item, state: 'waiting', message: null, repositoryId: null }));
    this.step = 4;
    this.importing = true;
    this.finishedAt = null;
    const batches: ImportItem[][] = [];
    for (let at = 0; at < items.length; at += BATCH) {
      batches.push(items.slice(at, at + BATCH));
    }
    const request = {
      provider: this.discovered.provider,
      instanceUrl: saved ? null : this.discovered.instanceUrl,
      token: saved ? null : this.token.trim(),
      providerId: saved ? this.savedProvider!.id : null,
      teamId: this.teamId,
      criticality: this.criticality
    };
    this.work.add(from(batches).pipe(
      concatMap(batch => {
        batch.forEach(item => this.row(item).state = 'adding');
        this.reportProgress();
        return this.importService.import({ ...request, repositories: batch });
      })
    ).subscribe({
      next: results => this.record(results),
      error: () => {
        this.rows.filter(row => row.state === 'adding' || row.state === 'waiting').forEach(row => {
          row.state = 'failed';
          row.message = 'Flow could not add the repository. Try again in a moment.';
        });
        this.finishImport();
      },
      complete: () => this.finishImport()
    }));
  }

  private record(results: ImportResult[]): void {
    results.forEach(result => {
      const row = this.rows.find(candidate => candidate.item.path === result.path);
      if (!row) {
        return;
      }
      row.repositoryId = result.repositoryId;
      row.message = result.message;
      row.state = result.status === 'CREATED' ? 'queued' : result.status === 'EXISTS' ? 'exists' : 'failed';
    });
    this.reportProgress();
  }

  private finishImport(): void {
    this.importing = false;
    const ids = this.addedIds;
    if (ids.length) {
      this.added.emit(ids);
    }
    if (this.keepSynced && this.canKeepSynced && this.discovered?.instanceUrl) {
      this.dashboardService.connectProvider({
        providerType: this.discovered.provider, apiUrl: this.discovered.instanceUrl,
        accessToken: this.token.trim(), defaultTeamId: this.teamId
      }).subscribe({ error: () => this.keepSynced = false });
    }
    this.follow(ids);
  }

  /** Watches the first scans of the added repositories until they are done, or for a while. */
  private follow(ids: number[]): void {
    if (!ids.length) {
      this.finishedAt = Date.now();
      this.reportProgress();
      return;
    }
    this.following = true;
    const started = Date.now();
    this.work.add(interval(POLL_MS).pipe(
      switchMap(() => this.listService.list({
        ids, teamIds: [], criticalities: [], search: '', attention: [], sort: 'NAME', ascending: true, page: 0, size: 100
      })),
      takeWhile(() => this.following && Date.now() - started < POLL_LIMIT_MS, true)
    ).subscribe({
      next: page => {
        page.items.forEach(item => this.applyScan(item));
        this.reportProgress();
        if (this.rows.every(row => row.state !== 'queued' && row.state !== 'scanning')) {
          this.stopFollowing();
        }
      },
      error: () => this.stopFollowing(),
      complete: () => this.stopFollowing()
    }));
  }

  private applyScan(item: RepositoryRow): void {
    const row = this.rows.find(candidate => candidate.repositoryId === item.id);
    if (!row) {
      return;
    }
    const running = Object.values(item.scanners).includes('RUNNING');
    row.state = running ? 'scanning' : item.lastScan ? 'scanned' : 'queued';
  }

  private stopFollowing(): void {
    if (!this.following) {
      return;
    }
    this.following = false;
    this.finishedAt = Date.now();
    this.added.emit(this.addedIds);
    this.reportProgress();
  }

  private row(item: ImportItem): ProgressRow {
    return this.rows.find(row => row.item === item)!;
  }

  get addedIds(): number[] {
    return this.rows.filter(row => row.repositoryId !== null).map(row => row.repositoryId!);
  }

  countIn(...states: ProgressState[]): number {
    return this.rows.filter(row => states.includes(row.state)).length;
  }

  /** The share of the work done: adding counts for half of each repository, its first scan for the other half. */
  get percentDone(): number {
    if (!this.rows.length) {
      return 0;
    }
    const weight: Record<ProgressState, number> = {
      waiting: 0, adding: 0.25, queued: 0.5, scanning: 0.75, scanned: 1, exists: 1, failed: 1
    };
    const done = this.rows.reduce((sum, row) => sum + weight[row.state], 0);
    return Math.round(100 * done / this.rows.length);
  }

  get summary(): string {
    const added = this.countIn('queued', 'scanning', 'scanned');
    if (this.importing) {
      return `Adding repositories: ${this.countIn('queued', 'scanning', 'scanned', 'exists', 'failed')} of ${this.rows.length}`;
    }
    if (this.following) {
      return `Scanning ${added} new ${added === 1 ? 'repository' : 'repositories'}: ${this.countIn('scanned')} done`;
    }
    return `${added} of ${this.rows.length} added`;
  }

  stateLabel(row: ProgressRow): string {
    switch (row.state) {
      case 'waiting': return 'Waiting';
      case 'adding': return 'Adding…';
      case 'queued': return this.following ? 'Added, scan queued' : 'Added';
      case 'scanning': return 'Scanning…';
      case 'scanned': return 'Scanned';
      case 'exists': return 'Already added';
      case 'failed': return 'Not added';
    }
  }

  private reportProgress(): void {
    this.progress.emit(!this.visible && this.busy ? this.summary : null);
  }

  // --- navigation -----------------------------------------------------------------------------------------------

  get canContinue(): boolean {
    switch (this.step) {
      case 1: return this.canCheck;
      case 2: return this.selected.size > 0;
      case 3: return this.teamId !== null && this.selected.size > 0;
      default: return false;
    }
  }

  next(): void {
    if (this.step === 1) {
      this.check();
    } else if (this.step === 2 && this.canContinue) {
      this.step = 3;
    } else if (this.step === 3 && this.canContinue) {
      this.start();
    }
  }

  back(): void {
    if (this.step === 3) {
      this.step = 2;
    } else if (this.step === 2) {
      this.step = 1;
    }
  }

  goTo(step: Step): void {
    if (this.step !== 4 && step < this.step && (step !== 2 || this.available.length)) {
      this.step = step;
    }
  }

  reset(): void {
    this.work.unsubscribe();
    this.work = new Subscription();
    this.step = 1;
    this.url = '';
    this.token = '';
    this.provider = null;
    this.savedProvider = null;
    this.sourceMode = 'url';
    this.sourceError = null;
    this.askProvider = false;
    this.discovered = null;
    this.selected = new Set();
    this.search = '';
    this.showArchived = false;
    this.criticality = 'NORMAL';
    this.keepSynced = false;
    this.rows = [];
    this.importing = false;
    this.following = false;
    this.finishedAt = null;
    this.progress.emit(null);
  }

  // --- formatting -----------------------------------------------------------------------------------------------

  providerLabel(provider: GitProvider | null | undefined): string {
    return PROVIDERS.find(candidate => candidate.key === provider)?.label ?? 'The provider';
  }

  count(value: number): string {
    return value.toLocaleString('en-US');
  }

  host(url: string): string {
    try {
      return new URL(url.trim()).host.toLowerCase();
    } catch {
      return '';
    }
  }

  private origin(url: string): string | null {
    try {
      return new URL(url.trim()).origin;
    } catch {
      return null;
    }
  }
}
