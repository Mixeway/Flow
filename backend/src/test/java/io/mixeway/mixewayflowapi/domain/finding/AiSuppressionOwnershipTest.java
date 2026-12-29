package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Comment;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The AI may undo only what it did itself, and a person who re-activates a finding the AI suppressed
 * has the last word. Runs without a database: the repository is mocked.
 */
class AiSuppressionOwnershipTest {

    private static final String LOCATION = "src/Dao.java:10";
    private static final String SNIPPET = "Code where problem is found: query(\"select \" + input)";
    private static final String SUPPRESSED_COMMENT = "Assessed and suppressed by AI";

    private FindingRepository findingRepository;
    private JiraTicketLifecycleService jiraTicketLifecycleService;
    private CreateFindingService createFindingService;
    private UpdateFindingService updateFindingService;

    private CodeRepo repo;
    private CodeRepoBranch main;
    private CodeRepoBranch feature;
    private Vulnerability vulnerability;

    @BeforeEach
    void setUp() {
        findingRepository = mock(FindingRepository.class);
        jiraTicketLifecycleService = mock(JiraTicketLifecycleService.class);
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
        when(vulnerability.getName()).thenReturn("SQL injection");
    }

    @Test
    void aiSuppressionSetsTheMarkerAndLeavesAComment() {
        Finding finding = existing(main, 1L);

        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
        assertEquals(Finding.SuppressedReason.FALSE_POSITIVE, finding.getSuppressedReason());
        assertTrue(finding.isSuppressedByAi());
        assertEquals(List.of(SUPPRESSED_COMMENT), comments(finding));
    }

    @Test
    void verdictChangeReopensWhatAiSuppressed() {
        Finding finding = existing(main, 1L);
        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        assess(finding, Finding.AiVerificationGrade.TRUE_POSITIVE);

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertFalse(finding.isSuppressedByAi());
        assertTrue(comments(finding).stream().anyMatch(message -> message.startsWith("Reopened by AI")));
    }

    @Test
    void personsFalsePositiveIsNotTakenOverWhenAiAgrees() {
        Finding finding = existing(main, 1L);
        finding.suppress("FALSE_POSITIVE");

        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        assertFalse(finding.isSuppressedByAi());
        assertEquals(List.of(), comments(finding));

        assess(finding, Finding.AiVerificationGrade.TRUE_POSITIVE);

        assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
    }

    @Test
    void findingReactivatedByAPersonStaysOpenOnTheNextScan() {
        Finding finding = suppressedByAiThenReactivatedByAPerson();

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertTrue(finding.isAiOverriddenByUser());
    }

    @Test
    void findingReactivatedByAPersonStaysOpenOnTheNextAssessment() {
        Finding finding = suppressedByAiThenReactivatedByAPerson();

        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, finding.getAiVerificationGrade());
    }

    @Test
    void expiredSuppressionDoesNotBlockAi() {
        Finding finding = existing(main, 1L);
        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        updateFindingService.reactivate(finding);

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertFalse(finding.isAiOverriddenByUser());
    }

    @Test
    void siblingSuppressedByAiIsOverriddenToo() {
        Finding onMain = existing(main, 1L);
        assess(onMain, Finding.AiVerificationGrade.FALSE_POSITIVE);
        Finding onFeature = existing(feature, 2L);
        onFeature.inheritSuppression(Finding.SuppressedReason.FALSE_POSITIVE, null, true);
        when(findingRepository.findAllByCodeRepoAndVulnerabilityAndLocation(repo, vulnerability, LOCATION))
                .thenReturn(List.of(onMain, onFeature));

        updateFindingService.reactivateAcrossBranches(onMain);

        assertEquals(Finding.Status.EXISTING, onFeature.getStatus());
        assertTrue(onFeature.isAiOverriddenByUser());
    }

    @Test
    void inheritedAiSuppressionKeepsTheMarker() {
        suppressedInRepo(suppression(true));
        Finding onFeature = finding(feature);

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.Status.SUPRESSED, onFeature.getStatus());
        assertTrue(onFeature.isSuppressedByAi());
    }

    @Test
    void overriddenFindingDoesNotInheritAnAiSuppression() {
        Finding finding = suppressedByAiThenReactivatedByAPerson();
        suppressedInRepo(suppression(true));

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
    }

    @Test
    void overriddenFindingStillInheritsAPersonsSuppression() {
        Finding finding = suppressedByAiThenReactivatedByAPerson();
        // The AI's suppression on an older branch must not hide the person's one behind it.
        suppressedInRepo(suppression(true), suppression(false));

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
        assertFalse(finding.isSuppressedByAi());
    }

    @Test
    void findingWithItsOwnTruePositiveVerdictDoesNotInheritAnAiSuppression() {
        Finding finding = graded(existing(main, 1L), Finding.AiVerificationGrade.TRUE_POSITIVE);
        suppressedInRepo(suppression(true));

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertNotReopenedByAi(finding);
        verify(jiraTicketLifecycleService, never()).onFindingSuppressed(finding);
    }

    @Test
    void verdictBroughtByTheScanCountsBeforeInheriting() {
        Finding finding = existing(main, 1L);
        suppressedInRepo(suppression(true));

        scan(main, List.of(finding), graded(finding(main), Finding.AiVerificationGrade.TRUE_POSITIVE));

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertEquals(Finding.AiVerificationGrade.TRUE_POSITIVE, finding.getAiVerificationGrade());
        assertNotReopenedByAi(finding);
        verify(jiraTicketLifecycleService, never()).onFindingSuppressed(finding);
    }

    @Test
    void newFindingWithItsOwnTruePositiveVerdictStaysNew() {
        suppressedInRepo(suppression(true));
        Finding finding = graded(finding(main), Finding.AiVerificationGrade.TRUE_POSITIVE);

        scan(main, List.of(), finding);

        verify(findingRepository).saveAndFlush(finding);
        assertEquals(Finding.Status.NEW, finding.getStatus());
        assertEquals(List.of(), comments(finding));
    }

    @Test
    void findingWithItsOwnTruePositiveVerdictStillInheritsAPersonsSuppression() {
        Finding finding = graded(existing(main, 1L), Finding.AiVerificationGrade.TRUE_POSITIVE);
        suppressedInRepo(suppression(false));

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
        assertFalse(finding.isSuppressedByAi());
    }

    @Test
    void personsSuppressionTakesOverTheFindingTheAiSuppressed() {
        Finding finding = existing(main, 1L);
        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);

        updateFindingService.suppressFindingAcrossBranches(finding, 3L, LOCATION, 7L, "ACCEPTED");

        assertEquals(Finding.SuppressedReason.ACCEPTED, finding.getSuppressedReason());
        assertFalse(finding.isSuppressedByAi());

        assess(finding, Finding.AiVerificationGrade.TRUE_POSITIVE);

        assertEquals(Finding.Status.SUPRESSED, finding.getStatus());
    }

    @Test
    void reactivatingAPersonsSuppressionTheAiAgreedWithStaysOpen() {
        Finding finding = existing(main, 1L);
        finding.suppress("FALSE_POSITIVE");
        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);
        updateFindingService.reactivateAcrossBranches(finding);

        scan(main, List.of(finding), finding(main));

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertTrue(finding.isAiOverriddenByUser());
    }

    @Test
    void siblingsSuppressedByAPersonAndByAiAreBothBlocked() {
        Finding onMain = graded(existing(main, 1L), Finding.AiVerificationGrade.FALSE_POSITIVE);
        onMain.suppress("FALSE_POSITIVE");
        Finding onFeature = existing(feature, 2L);
        onFeature.inheritSuppression(Finding.SuppressedReason.FALSE_POSITIVE, null, true);
        when(findingRepository.findAllByCodeRepoAndVulnerabilityAndLocation(repo, vulnerability, LOCATION))
                .thenReturn(List.of(onMain, onFeature));

        updateFindingService.reactivateAcrossBranches(onMain);

        assertEquals(Finding.Status.EXISTING, onMain.getStatus());
        assertTrue(onMain.isAiOverriddenByUser());
        assertEquals(Finding.Status.EXISTING, onFeature.getStatus());
        assertTrue(onFeature.isAiOverriddenByUser());
    }

    @Test
    void reactivatingAPersonsSuppressionWithoutAnAiVerdictSetsNoBlock() {
        Finding finding = existing(main, 1L);
        finding.suppress("FALSE_POSITIVE");

        updateFindingService.reactivateAcrossBranches(finding);

        assertEquals(Finding.Status.EXISTING, finding.getStatus());
        assertFalse(finding.isAiOverriddenByUser());
    }

    private static Finding graded(Finding finding, Finding.AiVerificationGrade grade) {
        finding.setAiVerification(grade, 0.9, "r", "rec");
        return finding;
    }

    private static void assertNotReopenedByAi(Finding finding) {
        assertTrue(comments(finding).stream().noneMatch(message -> message.startsWith("Reopened by AI")));
    }

    private Finding suppressedByAiThenReactivatedByAPerson() {
        Finding finding = existing(main, 1L);
        assess(finding, Finding.AiVerificationGrade.FALSE_POSITIVE);
        updateFindingService.reactivateAcrossBranches(finding);
        return finding;
    }

    private void assess(Finding finding, Finding.AiVerificationGrade grade) {
        when(findingRepository.findByBranchAndLocationAndSourceExcludingStatus(
                finding.getCodeRepoBranch(), LOCATION, Finding.Source.SAST, Finding.Status.REMOVED))
                .thenReturn(List.of(finding));
        createFindingService.saveAiVerification(LOCATION, finding.getCodeRepoBranch(), Finding.Source.SAST,
                grade, 0.9, "r", "rec");
    }

    private void scan(CodeRepoBranch branch, List<Finding> knownOnBranch, Finding... scanned) {
        when(findingRepository.findBySourceAndCodeRepoBranchAndCodeRepo(Finding.Source.SAST, branch, repo))
                .thenReturn(new ArrayList<>(knownOnBranch));
        createFindingService.saveFindings(new ArrayList<>(List.of(scanned)), branch, repo, Finding.Source.SAST, null);
    }

    private void suppressedInRepo(SuppressedFindingProjection... suppressions) {
        when(findingRepository.findSuppressedInRepo(repo)).thenReturn(List.of(suppressions));
    }

    private SuppressedFindingProjection suppression(boolean byAi) {
        SuppressedFindingProjection suppression = mock(SuppressedFindingProjection.class);
        when(suppression.getVulnerabilityId()).thenReturn(7L);
        when(suppression.getLocation()).thenReturn(LOCATION);
        when(suppression.getSuppressedReason()).thenReturn(Finding.SuppressedReason.FALSE_POSITIVE);
        when(suppression.getSuppressedByAi()).thenReturn(byAi);
        return suppression;
    }

    private Finding finding(CodeRepoBranch branch) {
        return new Finding(vulnerability, null, branch, repo, null, SNIPPET, LOCATION, Finding.Severity.HIGH, Finding.Source.SAST);
    }

    private Finding existing(CodeRepoBranch branch, long id) {
        Finding finding = finding(branch);
        ReflectionTestUtils.setField(finding, "id", id);
        finding.updateStatus(Finding.Status.EXISTING, null);
        return finding;
    }

    private static List<String> comments(Finding finding) {
        return finding.getComments().stream().map(Comment::getMessage).toList();
    }
}
