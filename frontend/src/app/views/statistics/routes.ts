import { Routes } from '@angular/router';
import { StatisticsComponent } from './statistics.component';
import { SecurityDashboardComponent } from '../security-dashboard/security-dashboard.component';

export const routes: Routes = [
  {
    path: '',
    component: StatisticsComponent,
    data: {
      title: 'Statistics'
    }
  },
  {
    // The previous statistics page, kept for one release while the new one settles.
    path: 'legacy',
    component: SecurityDashboardComponent,
    data: {
      title: 'Previous statistics'
    }
  }
];
