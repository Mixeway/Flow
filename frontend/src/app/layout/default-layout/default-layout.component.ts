import { Component } from '@angular/core';
import {NavigationEnd, Router, RouterLink, RouterOutlet} from '@angular/router';
import { NgScrollbar } from 'ngx-scrollbar';

import {IconDirective, IconSetService} from '@coreui/icons-angular';
import {
  ContainerComponent,
  ShadowOnScrollDirective,
  SidebarBrandComponent,
  SidebarComponent,
  SidebarFooterComponent,
  SidebarHeaderComponent,
  SidebarNavComponent,
  SidebarToggleDirective,
  SidebarTogglerDirective
} from '@coreui/angular';

import { DefaultFooterComponent, DefaultHeaderComponent } from './';
import { getNavItems } from './_nav';
import {FormBuilder} from "@angular/forms";
import {freeSet} from "@coreui/icons";
import {SettingsService} from "../../service/SettingsService";
import { FlowLogoComponent } from '../flow-logo/flow-logo.component';

function isOverflown(element: HTMLElement) {
  return (
    element.scrollHeight > element.clientHeight ||
    element.scrollWidth > element.clientWidth
  );
}

@Component({
  selector: 'app-dashboard',
  templateUrl: './default-layout.component.html',
  styleUrls: ['./default-layout.component.scss'],
  standalone: true,
  imports: [
    SidebarComponent,
    SidebarHeaderComponent,
    SidebarBrandComponent,
    RouterLink,
    IconDirective,
    NgScrollbar,
    SidebarNavComponent,
    SidebarFooterComponent,
    SidebarToggleDirective,
    SidebarTogglerDirective,
    DefaultHeaderComponent,
    ShadowOnScrollDirective,
    ContainerComponent,
    RouterOutlet,
    DefaultFooterComponent,
    FlowLogoComponent
  ]
})
export class DefaultLayoutComponent {
  // Resolved per instance, not at module load: the role is only known after login, and a
  // module-level constant kept a stale menu when the signed-in user changed.
  public navItems = getNavItems();
  /** Settings sits a little wider than the shared page width so the tabs stay on one row. */
  wideContent = false;

  constructor(public iconSet: IconSetService, private fb: FormBuilder, private router: Router, private settingsService: SettingsService) {
    // iconSet singleton
    iconSet.icons = { ...freeSet, ...iconSet };
    this.wideContent = this.isWidePage(this.router.url);
    this.router.events.subscribe(event => {
      if (event instanceof NavigationEnd) {
        this.wideContent = this.isWidePage(event.urlAfterRedirects);
      }
    });
  }

  private isWidePage(url: string): boolean {
    return url.includes('/admin/settings');
  }

  onScrollbarUpdate($event: any) {
    // if ($event.verticalUsed) {
    // console.log('verticalUsed', $event.verticalUsed);
    // }
  }
}
