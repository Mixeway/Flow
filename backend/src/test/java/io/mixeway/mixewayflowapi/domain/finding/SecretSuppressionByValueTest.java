package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.projection.SuppressedFindingProjection;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingEventRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.UpdateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.component.GetOrCreateComponentService;
import io.mixeway.mixewayflowapi.domain.jira.JiraTicketLifecycleService;
import io.mixeway.mixewayflowapi.domain.suppressrule.CheckSuppressRuleService;
import io.mixeway.mixewayflowapi.domain.vulnerability.GetOrCreateVulnerabilityService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Two secrets on one line are two findings, so a suppression of one of them - its inheritance and its
 * lifting too - must not reach the other. Runs without a database: the repository is mocked.
 */
class SecretSuppressionByValueTest {

    private static final String LOCATION = "a.env:3";

    private FindingRepository findingRepository;
    private CreateFindingService createFindingService;
    private UpdateFindingService updateFindingService;

    private CodeRepo repo;
    private CodeRepoBranch main;
    private CodeRepoBranch feature;
    private Vulnerability vulnerability;
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        findingRepository = mock(FindingRepository.class);
        JiraTicketLifecycleService jiraTicketLifecycleService = mock(JiraTicketLifecycleService.class);
        when(findingRepository.saveAndFlush(any(Finding.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(findingRepository.save(any(Finding.class))).thenAnswer(invocation -> invocation.getArgument(0));

        createFindingService = new CreateFindingService(
                findingRepository,
                mock(GetOrCreateVulnerabilityService.class),
                mock(CheckSuppressRuleService.class),
                mock(GetOrCreateComponentService.class),
                mock(UpdateCodeRepoService.class),
                mock(CodeRepoRepository.class),
                jiraTicketLifecycleService,
                mock(ApplicationEventPublisher.class));
        updateFindingService = new UpdateFindingService(findingRepository, mock(FindingEventRepository.class), mock(EntityManager.class),
                jiraTicketLifecycleService, mock(ApplicationEventPublisher.class));

        repo = mock(CodeRepo.class);
        when(repo.getName()).thenReturn("repo");
        when(repo.getRepourl()).thenReturn("https://git.example.test/repo");
        main = mock(CodeRepoBranch.class);
        feature = mock(CodeRepoBranch.class);
        vulnerability = mock(Vulnerability.class);
        when(vulnerability.getId()).thenReturn(7L);
        when(vulnerability.getName()).thenReturn("Generic API Key");
    }

    @Test
    void suppressingOneValueLeavesTheOtherValueOnTheLineOpen() {
        Finding first = row(main, "K1");
        Finding second = row(main, "K2");
        Finding firstOnFeature = row(feature, "K1");
        rowsAtTheLocation(first, second, firstOnFeature);

        updateFindingService.suppressFindingAcrossBranches(first, 3L, LOCATION, 7L, "ACCEPTED");

        assertEquals(Finding.Status.SUPRESSED, first.getStatus());
        assertEquals(Finding.Status.SUPRESSED, firstOnFeature.getStatus());
        assertEquals(Finding.Status.EXISTING, second.getStatus());
        verifyNoBulkSuppression();
    }

    @Test
    void reactivatingOneValueLeavesTheOtherSuppressed() {
        Finding first = row(main, "K1");
        first.suppress("ACCEPTED");
        Finding second = row(main, "K2");
        second.suppress("ACCEPTED");
        rowsAtTheLocation(first, second);

        updateFindingService.reactivateAcrossBranches(first);

        assertEquals(Finding.Status.EXISTING, first.getStatus());
        assertEquals(Finding.Status.SUPRESSED, second.getStatus());
    }

    @Test
    void mockReplacedByARealKeyOnTheSameLineIsANewOpenFinding() {
        Finding mockKey = row(main, "K1");
        mockKey.suppressByAi();
        suppressedInRepo(suppression("K1", true));
        Finding realKey = secret(main, "K2");

        scan(main, List.of(mockKey), realKey);

        verify(findingRepository).saveAndFlush(same(realKey));
        assertEquals(Finding.Status.NEW, realKey.getStatus());
        assertEquals(Finding.Severity.CRITICAL, realKey.getSeverity());
        assertFalse(realKey.isSuppressedByAi());
        assertEquals(Finding.Status.SUPRESSED, mockKey.getStatus());
    }

    @Test
    void sameValueOnAnotherBranchInheritsTheSuppression() {
        suppressedInRepo(suppression("K1", false));
        Finding onFeature = secret(feature, "K1");

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.Status.SUPRESSED, onFeature.getStatus());
    }

    @Test
    void personsSuppressionOfTheSameValueIsFoundBehindTheOtherSuppressions() {
        suppressedInRepo(suppression("K2", false), suppression("K1", true), suppression("K1", false));
        Finding onFeature = secret(feature, "K1");

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.Status.SUPRESSED, onFeature.getStatus());
        assertFalse(onFeature.isSuppressedByAi());
    }

    @Test
    void sastSuppressionStillGoesThroughTheBulkUpdate() {
        Finding finding = new Finding(vulnerability, null, main, repo, null, "Code where problem is found: x",
                LOCATION, Finding.Severity.HIGH, Finding.Source.SAST);
        finding.identifyBy(FindingFingerprint.of(finding));

        updateFindingService.suppressFindingAcrossBranches(finding, 3L, LOCATION, 7L, "ACCEPTED");

        verify(findingRepository).bulkSuppressInRepoForSameVulnAndLocation(3L, 7L, LOCATION,
                Finding.SuppressedReason.ACCEPTED, null);
        verify(findingRepository).takeOverAiSuppressionsInRepo(3L, 7L, LOCATION,
                Finding.SuppressedReason.ACCEPTED, null);
    }

    @Test
    void personsSuppressionOfAValueTakesOverItsRowsTheAiSuppressed() {
        Finding first = row(main, "K1");
        first.suppressByAi();
        Finding second = row(main, "K2");
        second.suppressByAi();
        Finding firstOnFeature = row(feature, "K1");
        rowsAtTheLocation(first, second, firstOnFeature);

        updateFindingService.suppressFindingAcrossBranches(firstOnFeature, 3L, LOCATION, 7L, "ACCEPTED");

        for (Finding finding : List.of(firstOnFeature, first)) {
            assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
            assertEquals(Finding.SuppressedReason.ACCEPTED, finding.getSuppressedReason());
            assertFalse(finding.isSuppressedByAi());
        }
        assertEquals(Finding.SuppressedReason.FALSE_POSITIVE, second.getSuppressedReason());
        assertTrue(second.isSuppressedByAi());
        verifyNoBulkSuppression();
    }

    private void verifyNoBulkSuppression() {
        verify(findingRepository, never()).bulkSuppressInRepoForSameVulnAndLocation(
                anyLong(), anyLong(), anyString(), any(), any());
        verify(findingRepository, never()).takeOverAiSuppressionsInRepo(
                anyLong(), anyLong(), anyString(), any(), any());
    }

    private void rowsAtTheLocation(Finding... rows) {
        when(findingRepository.findAllByCodeRepoAndVulnerabilityAndLocation(repo, vulnerability, LOCATION))
                .thenReturn(List.of(rows));
    }

    private void scan(CodeRepoBranch branch, List<Finding> knownOnBranch, Finding... scanned) {
        when(findingRepository.findBySourceAndCodeRepoBranchAndCodeRepo(Finding.Source.SECRETS, branch, repo))
                .thenReturn(new ArrayList<>(knownOnBranch));
        createFindingService.saveFindings(new ArrayList<>(List.of(scanned)), branch, repo, Finding.Source.SECRETS, null);
    }

    private void suppressedInRepo(SuppressedFindingProjection... suppressions) {
        when(findingRepository.findSuppressedInRepo(repo)).thenReturn(List.of(suppressions));
    }

    private SuppressedFindingProjection suppression(String value, boolean byAi) {
        SuppressedFindingProjection suppression = mock(SuppressedFindingProjection.class);
        when(suppression.getVulnerabilityId()).thenReturn(7L);
        when(suppression.getLocation()).thenReturn(LOCATION);
        when(suppression.getFingerprint()).thenReturn(FindingFingerprint.ofSecret("a.env", "rule", value));
        when(suppression.getSuppressedReason()).thenReturn(Finding.SuppressedReason.FALSE_POSITIVE);
        when(suppression.getSuppressedByAi()).thenReturn(byAi);
        return suppression;
    }

    private Finding secret(CodeRepoBranch branch, String value) {
        Finding finding = new Finding(vulnerability, null, branch, repo, null,
                "Found Secret in file a.env. Full fingerprint: c0ffee:a.env:rule:3",
                LOCATION, Finding.Severity.CRITICAL, Finding.Source.SECRETS);
        finding.identifyBy(FindingFingerprint.ofSecret("a.env", "rule", value));
        return finding;
    }

    /** A finding the branch already has. */
    private Finding row(CodeRepoBranch branch, String value) {
        Finding finding = secret(branch, value);
        ReflectionTestUtils.setField(finding, "id", nextId++);
        finding.updateStatus(Finding.Status.EXISTING, null);
        return finding;
    }
}
