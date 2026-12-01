import { Observable } from 'rxjs';
import { Criticality, StatsFilter } from '../../model/stats-v2.models';
import { CriticalityService } from '../../service/CriticalityService';

/** Whether the user's role lets them set criticality; the server decides for which assets. */
export function canSetCriticality(): boolean {
  const role = localStorage.getItem('userRole');
  return role === 'ADMIN' || role === 'TEAM_MANAGER';
}

/** Sets the criticality of a repository, or of a cloud subscription when the filter counts cloud findings. */
export function changeCriticality(service: CriticalityService, filter: StatsFilter, assetId: number,
                                  criticality: Criticality): Observable<void> {
  return filter.assetType === 'CLOUD'
    ? service.changeCloudSubscription(assetId, criticality)
    : service.changeRepository(assetId, criticality);
}
