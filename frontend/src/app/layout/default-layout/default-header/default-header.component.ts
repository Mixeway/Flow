import { Component, computed, DestroyRef, inject, Input } from '@angular/core';
import {
  BreadcrumbRouterComponent,
  ColorModeService,
  ContainerComponent,
  DropdownComponent,
  DropdownDividerDirective,
  DropdownHeaderDirective,
  DropdownItemDirective,
  DropdownMenuDirective,
  DropdownToggleDirective,
  HeaderComponent,
  HeaderNavComponent,
  HeaderTogglerDirective,
  NavItemComponent,
  NavLinkDirective, ProgressBarComponent,
  ProgressBarDirective,
  ProgressComponent,
  SidebarToggleDirective,
  TextColorDirective,
  ThemeDirective
} from '@coreui/angular';
import {NgClass, NgIf, NgStyle, NgTemplateOutlet} from '@angular/common';
import { ActivatedRoute, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { IconDirective } from '@coreui/icons-angular';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { delay, filter, finalize, map, tap } from 'rxjs/operators';
import {AppConfigService} from "../../../service/AppConfigService";
import { AuthService } from '../../../service/AuthService';

@Component({
  selector: 'app-default-header',
  templateUrl: './default-header.component.html',
  styleUrls: ['./default-header.component.scss'],
  standalone: true,
  imports: [ContainerComponent, HeaderTogglerDirective, SidebarToggleDirective, IconDirective, HeaderNavComponent, NavItemComponent, NavLinkDirective, RouterLink, RouterLinkActive, NgTemplateOutlet, BreadcrumbRouterComponent, ThemeDirective, DropdownComponent, DropdownToggleDirective, TextColorDirective, DropdownMenuDirective, DropdownHeaderDirective, DropdownItemDirective, ProgressBarDirective, ProgressComponent, NgStyle, ProgressBarComponent, NgIf, NgClass]
})
export class DefaultHeaderComponent extends HeaderComponent {

  appInfo: any = null;
  loading = true;


  readonly #activatedRoute: ActivatedRoute = inject(ActivatedRoute);
  readonly #colorModeService = inject(ColorModeService);
  readonly colorMode = this.#colorModeService.colorMode;
  readonly #destroyRef: DestroyRef = inject(DestroyRef);

  readonly colorModes = [
    { name: 'light', text: 'Light', icon: 'cilSun' },
    { name: 'dark', text: 'Dark', icon: 'cilMoon' },
    { name: 'auto', text: 'Auto', icon: 'cilContrast' }
  ];

  readonly icons = computed(() => {
    const currentMode = this.colorMode();
    return this.colorModes.find(mode=> mode.name === currentMode)?.icon ?? 'cilSun';
  });

  constructor(
    private appInfoService: AppConfigService,
    private authService: AuthService,
    private router: Router
  ) {
    super();
    this.#colorModeService.localStorageItemName.set('coreui-free-angular-admin-template-theme-default');
    this.#colorModeService.eventName.set('ColorSchemeChange');

    this.#activatedRoute.queryParams
      .pipe(
        delay(1),
        map(params => <string>params['theme']?.match(/^[A-Za-z0-9\s]+/)?.[0]),
        filter(theme => ['dark', 'light', 'auto'].includes(theme)),
        tap(theme => {
          this.colorMode.set(theme);
        }),
        takeUntilDestroyed(this.#destroyRef)
      )
      .subscribe();
    this.loadAppInfo();
  }

  // Add this method
  loadAppInfo(): void {
    this.loading = true;
    this.appInfoService.getAppModeInfo().subscribe({
      next: (data) => {
        this.appInfo = data;
        this.loading = false;
      },
      error: (err) => {
        console.error('Failed to load app info:', err);
        this.loading = false;
      }
    });
  }

  @Input() sidebarId: string = 'sidebar1';

  get userInitials(): string {
    const role = localStorage.getItem('userRole') || 'USER';
    if (role === 'ADMIN') {
      return 'AD';
    }
    if (role === 'TEAM_MANAGER') {
      return 'TM';
    }
    return 'U';
  }

  public logout(): void {
    localStorage.removeItem('userRole');
    this.authService.logout().pipe(
      finalize(() => {
        void this.router.navigateByUrl('/login');
      })
    ).subscribe({
      error: (err) => console.error('Logout failed', err)
    });
  }

}
