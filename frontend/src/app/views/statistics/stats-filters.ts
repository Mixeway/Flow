import { StatsFilter } from '../../model/stats-v2.models';

/** The filter narrowed to one repository, or one cloud subscription when it counts cloud findings. */
export function withAsset(filter: StatsFilter, assetId: number): StatsFilter {
  return filter.assetType === 'CLOUD'
    ? { ...filter, subscriptionIds: [assetId], repoIds: [] }
    : { ...filter, repoIds: [assetId], subscriptionIds: [] };
}

/** The bucket length the server picks for the period when the filter does not say. */
export function granularityOf(filter: StatsFilter): 'DAY' | 'WEEK' | 'MONTH' {
  const days = (Date.parse(filter.to) - Date.parse(filter.from)) / 86_400_000 + 1;
  return days <= 31 ? 'DAY' : days <= 180 ? 'WEEK' : 'MONTH';
}
