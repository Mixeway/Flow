package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.UpdateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.component.GetOrCreateComponentService;
import io.mixeway.mixewayflowapi.domain.jira.JiraTicketLifecycleService;
import io.mixeway.mixewayflowapi.domain.suppressrule.CheckSuppressRuleService;
import io.mixeway.mixewayflowapi.domain.vulnerability.GetOrCreateVulnerabilityService;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningAlert;
import io.mixeway.mixewayflowapi.integrations.scanner.secrets.dto.SecretScanningOccurrence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A secret is one value at one place. Running the scanner again has to find the row it already has, whatever
 * severity is in force on it and whichever line the value is on now, instead of creating a second one.
 */
class SecretRescanTest {

    private FindingRepository findingRepository;
    private JiraTicketLifecycleService jiraTicketLifecycleService;
    private CreateFindingService createFindingService;

    private CodeRepo repo;
    private CodeRepoBranch main;
    private Vulnerability vulnerability;
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        findingRepository = mock(FindingRepository.class);
        jiraTicketLifecycleService = mock(JiraTicketLifecycleService.class);
        when(findingRepository.saveAndFlush(any(Finding.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(findingRepository.findSuppressedInRepo(any())).thenReturn(List.of());

        vulnerability = vulnerability(7L);
        GetOrCreateVulnerabilityService vulnerabilities = mock(GetOrCreateVulnerabilityService.class);
        when(vulnerabilities.getOrCreate(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(vulnerability);

        createFindingService = new CreateFindingService(
                findingRepository,
                vulnerabilities,
                mock(CheckSuppressRuleService.class),
                mock(GetOrCreateComponentService.class),
                mock(UpdateCodeRepoService.class),
                mock(CodeRepoRepository.class),
                jiraTicketLifecycleService,
                mock(ApplicationEventPublisher.class));

        repo = mock(CodeRepo.class);
        when(repo.getName()).thenReturn("repo");
        main = mock(CodeRepoBranch.class);
    }

    @Test
    void loweredSecretIsTheSameRowOnRescan() {
        Finding row = row("a.env:3", "K");
        row.adjustSeverity(Finding.Severity.HIGH);
        Finding scanned = secret("a.env:3", "K");

        scan(List.of(row), scanned);

        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertEquals(Finding.Severity.HIGH, row.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, row.getOriginalSeverity());
        verifyNoNewRows(scanned);
    }

    @Test
    void secretSuppressedByAiStaysSuppressedOnRescan() {
        Finding row = row("a.env:3", "K");
        row.suppressByAi();
        Finding scanned = secret("a.env:3", "K");

        scan(List.of(row), scanned);

        assertEquals(Finding.Status.SUPRESSED, row.getStatus());
        assertTrue(row.isSuppressedByAi());
        verifyNoNewRows(scanned);
    }

    @Test
    void loweredSecretFollowsItsLine() {
        Finding row = row("a.env:3", "K");
        row.adjustSeverity(Finding.Severity.HIGH);
        Finding scanned = secret("a.env:9", "K");

        scan(List.of(row), scanned);

        assertEquals("a.env:9", row.getLocation());
        assertEquals(Finding.Severity.HIGH, row.getSeverity());
        verifyNoNewRows(scanned);
    }

    @Test
    void neighbouringSecretsKeepTheirOwnRows() {
        Finding first = row("a.env:3", "K1");
        first.adjustSeverity(Finding.Severity.HIGH);
        Finding second = row("a.env:4", "K2");
        Finding scannedFirst = secret("a.env:4", "K1");
        Finding scannedSecond = secret("a.env:5", "K2");

        scan(List.of(first, second), scannedFirst, scannedSecond);

        assertEquals("a.env:4", first.getLocation());
        assertEquals(Finding.Severity.HIGH, first.getSeverity());
        assertEquals("a.env:5", second.getLocation());
        assertEquals(Finding.Severity.CRITICAL, second.getSeverity());
        assertEquals(Finding.Status.EXISTING, first.getStatus());
        assertEquals(Finding.Status.EXISTING, second.getStatus());
        verifyNoNewRows(scannedFirst, scannedSecond);
    }

    @Test
    void sameValueTwiceInAFileMovesInLineOrder() {
        Finding first = row("a.env:3", "K");
        Finding second = row("a.env:10", "K");
        Finding scannedFirst = secret("a.env:5", "K");
        Finding scannedSecond = secret("a.env:12", "K");

        scan(List.of(first, second), scannedFirst, scannedSecond);

        assertEquals("a.env:5", first.getLocation());
        assertEquals("a.env:12", second.getLocation());
        verifyNoNewRows(scannedFirst, scannedSecond);
    }

    @Test
    void removedLoweredSecretComesBackAsTheSameRow() {
        Finding row = row("a.env:3", "K");
        row.adjustSeverity(Finding.Severity.HIGH);
        row.updateStatus(Finding.Status.REMOVED, null);
        Finding scanned = secret("a.env:3", "K");

        scan(List.of(row), scanned);

        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertEquals(Finding.Severity.HIGH, row.getSeverity());
        verifyNoNewRows(scanned);
    }

    @Test
    void twoValuesOnOneLineAreTwoFindings() {
        Finding first = secret("a.env:3", "K1");
        Finding second = secret("a.env:3", "K2");

        scan(List.of(), first, second);

        // New findings are all equal to each other, so they are told apart by instance.
        verify(findingRepository).saveAndFlush(same(first));
        verify(findingRepository).saveAndFlush(same(second));
    }

    @Test
    void twoValuesOnOneLineKeepTheirRowsOnRescan() {
        Finding first = row("a.env:3", "K1");
        Finding second = row("a.env:3", "K2");
        Finding scannedFirst = secret("a.env:3", "K1");
        Finding scannedSecond = secret("a.env:3", "K2");

        scan(List.of(first, second), scannedFirst, scannedSecond);

        assertEquals(Finding.Status.EXISTING, first.getStatus());
        assertEquals(Finding.Status.EXISTING, second.getStatus());
        verifyNoNewRows(scannedFirst, scannedSecond);
    }

    @Test
    void sameValueFoundByTwoRulesStaysTwoFindings() {
        Finding first = secret(vulnerability, "a.env:3", "K");
        Finding second = secret(vulnerability(8L), "a.env:3", "K");

        scan(List.of(), first, second);

        verify(findingRepository).saveAndFlush(same(first));
        verify(findingRepository).saveAndFlush(same(second));
    }

    @Test
    void rowWithoutAFingerprintIsRecognisedAtItsLine() {
        Finding row = row("a.env:3", "K");
        ReflectionTestUtils.setField(row, "fingerprint", null);
        Finding scanned = secret("a.env:3", "K");

        scan(List.of(row), scanned);

        assertNotNull(row.getFingerprint());
        verifyNoNewRows(scanned);
    }

    @Test
    void loweredGitHubAlertKeepsItsRowAndItsAssessment() {
        Finding row = alert();
        ReflectionTestUtils.setField(row, "id", nextId++);
        row.updateStatus(Finding.Status.EXISTING, null);
        when(findingRepository.findByCodeRepoBranchAndSourceAndFingerprintIn(eq(main), eq(Finding.Source.SECRETS), any()))
                .thenReturn(List.of(row));
        createFindingService.saveSecretAssessment(main, List.of(CreateFindingService.SecretRow.of(row)),
                new SecretAssessment(SecretClassification.TEST_CREDENTIAL, 0.85, "why", "rotate"));
        Finding scanned = alert();

        scan(List.of(row), scanned);

        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertEquals(Finding.Severity.HIGH, row.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, row.getOriginalSeverity());
        assertEquals("TEST_CREDENTIAL", row.getAiClassification());
        assertEquals("why", row.getAiVerificationReasoning());
        verifyNoNewRows(scanned);
    }

    @Test
    void repeatedRescansKeepTheRowCount() {
        Finding first = row("a.env:3", "K1");
        Finding second = row("a.env:4", "K2");
        List<Finding> scanned = new ArrayList<>();

        for (int i = 0; i < 3; i++) {
            Finding scannedFirst = secret("a.env:3", "K1");
            Finding scannedSecond = secret("a.env:4", "K2");
            scan(List.of(first, second), scannedFirst, scannedSecond);
            scanned.add(scannedFirst);
            scanned.add(scannedSecond);
        }

        verifyNoNewRows(scanned.toArray(Finding[]::new));
        assertEquals(Finding.Status.EXISTING, first.getStatus());
        assertEquals(Finding.Status.EXISTING, second.getStatus());
        verify(jiraTicketLifecycleService, never()).onFindingRemoved(any());
    }

    private void scan(List<Finding> knownOnBranch, Finding... scanned) {
        when(findingRepository.findBySourceAndCodeRepoBranchAndCodeRepo(Finding.Source.SECRETS, main, repo))
                .thenReturn(new ArrayList<>(knownOnBranch));
        createFindingService.saveFindings(new ArrayList<>(List.of(scanned)), main, repo, Finding.Source.SECRETS, null);
    }

    private void verifyNoNewRows(Finding... scanned) {
        for (Finding finding : scanned) {
            verify(findingRepository, never()).saveAndFlush(finding);
        }
    }

    private static Vulnerability vulnerability(long id) {
        Vulnerability vulnerability = mock(Vulnerability.class);
        when(vulnerability.getId()).thenReturn(id);
        return vulnerability;
    }

    /** A GitHub secret scanning alert as a scan records it. */
    private Finding alert() {
        SecretScanningAlert alert = new SecretScanningAlert();
        alert.setNumber(4);
        alert.setSecretType("generic_token");
        alert.setSecret("K");
        return createFindingService.mapSecretScanningOccurrenceToFinding(
                new SecretScanningOccurrence(alert, "c0ffee00".repeat(5), "src/app.py", 12), repo, main);
    }

    private Finding secret(String location, String value) {
        return secret(vulnerability, location, value);
    }

    private Finding secret(Vulnerability vulnerability, String location, String value) {
        String file = location.substring(0, location.lastIndexOf(':'));
        Finding finding = new Finding(vulnerability, null, main, repo, null,
                "Found Secret in file " + file + ". Full fingerprint: c0ffee:" + file + ":rule:1",
                location, Finding.Severity.CRITICAL, Finding.Source.SECRETS);
        finding.identifyBy(FindingFingerprint.ofSecret(file, "rule", value));
        return finding;
    }

    /** A finding the branch already has. */
    private Finding row(String location, String value) {
        Finding finding = secret(location, value);
        ReflectionTestUtils.setField(finding, "id", nextId++);
        finding.updateStatus(Finding.Status.EXISTING, null);
        return finding;
    }
}
