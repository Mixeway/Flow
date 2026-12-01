/**
 * A link to where a finding is: the line in the provider's file view for code findings (GitLab, GitHub, Gitea),
 * the URL for DAST. Null when the location is not a file and line, or the provider is not one of those.
 */
export function providerFileLink(repoData: any, branchName: string | null | undefined,
                                 finding: { source: string; location: string }): string | null {
  if (finding.source === 'DAST') {
    return finding.location?.startsWith('http') ? finding.location : null;
  }
  if (!['SAST', 'IAC', 'SECRETS'].includes(finding.source) || !repoData?.repourl) {
    return null;
  }
  const match = (finding.location || '').match(/^(.*):(\d+)$/);
  if (!match) {
    return null;
  }
  const base = String(repoData.repourl).replace(/\.git$/, '').replace(/\/$/, '');
  const branch = encodeURIComponent(branchName || repoData?.defaultBranch?.name || 'HEAD');
  const type = String(repoData?.type || providerFromHost(base)).toUpperCase();
  if (type === 'GITHUB') {
    return `${base}/blob/${branch}/${match[1]}#L${match[2]}`;
  }
  if (type === 'GITEA') {
    return `${base}/src/branch/${branch}/${match[1]}#L${match[2]}`;
  }
  if (type === 'GITLAB') {
    return `${base}/-/blob/${branch}/${match[1]}#L${match[2]}`;
  }
  return null;
}

/** The provider a URL's host names, for repositories saved without a type. */
function providerFromHost(url: string): string {
  const host = (() => {
    try {
      return new URL(url).hostname.toLowerCase();
    } catch {
      return '';
    }
  })();
  return host.includes('gitlab') ? 'GITLAB' : host.includes('github') ? 'GITHUB' : host.includes('gitea') ? 'GITEA' : '';
}
