package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.CodeRepoBranch;
import io.mixeway.mixewayflowapi.db.entity.Comment;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import io.mixeway.mixewayflowapi.db.repository.CodeRepoRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import io.mixeway.mixewayflowapi.domain.coderepo.UpdateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.component.GetOrCreateComponentService;
import io.mixeway.mixewayflowapi.domain.jira.JiraTicketLifecycleService;
import io.mixeway.mixewayflowapi.domain.suppressrule.CheckSuppressRuleService;
import io.mixeway.mixewayflowapi.domain.vulnerability.GetOrCreateVulnerabilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What each class of AI assessment does to a secret finding, and how an assessment stays with the secret's value
 * across rescans and branches. Runs without a database: the repository is mocked.
 */
class SecretAssessmentTest {

    private FindingRepository findingRepository;
    private CreateFindingService createFindingService;

    private CodeRepo repo;
    private CodeRepoBranch main;
    private CodeRepoBranch feature;
    private Vulnerability vulnerability;
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        findingRepository = mock(FindingRepository.class);
        when(findingRepository.saveAndFlush(any(Finding.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(findingRepository.save(any(Finding.class))).thenAnswer(invocation -> invocation.getArgument(0));

        createFindingService = new CreateFindingService(
                findingRepository,
                mock(GetOrCreateVulnerabilityService.class),
                mock(CheckSuppressRuleService.class),
                mock(GetOrCreateComponentService.class),
                mock(UpdateCodeRepoService.class),
                mock(CodeRepoRepository.class),
                mock(JiraTicketLifecycleService.class),
                mock(ApplicationEventPublisher.class));

        main = mock(CodeRepoBranch.class);
        when(main.getId()).thenReturn(1L);
        feature = mock(CodeRepoBranch.class);
        when(feature.getId()).thenReturn(2L);
        repo = mock(CodeRepo.class);
        when(repo.getName()).thenReturn("repo");
        when(repo.getDefaultBranch()).thenReturn(main);
        vulnerability = mock(Vulnerability.class);
        when(vulnerability.getId()).thenReturn(7L);
        when(vulnerability.getName()).thenReturn("Generic API Key");
    }

    @Test
    void testCredentialBecomesHighAndRemembersCritical() {
        Finding row = row(main, "a.env:3", "K");

        int updated = assess(row, SecretClassification.TEST_CREDENTIAL);

        assertEquals(1, updated);
        assertEquals(Finding.Severity.HIGH, row.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, row.getOriginalSeverity());
        assertEquals(Finding.AiVerificationGrade.TRUE_POSITIVE, row.getAiVerificationGrade());
        assertEquals("TEST_CREDENTIAL", row.getAiClassification());
        assertEquals("why", row.getAiVerificationReasoning());
        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertHasComment(row, "AI assessment: test credential — severity changed from CRITICAL to HIGH");
        verify(findingRepository).save(same(row));
    }

    @Test
    void publicKeyMaterialBecomesInfo() {
        Finding row = row(main, "a.env:3", "K");

        assess(row, SecretClassification.PUBLIC_KEY_MATERIAL);

        assertEquals(Finding.Severity.INFO, row.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, row.getOriginalSeverity());
    }

    @Test
    void publicIdentifierBecomesLow() {
        Finding row = row(main, "a.env:3", "K");

        assess(row, SecretClassification.PUBLIC_IDENTIFIER);

        assertEquals(Finding.Severity.LOW, row.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, row.getOriginalSeverity());
    }

    @Test
    void mockIsSuppressedAndStaysCritical() {
        Finding row = row(main, "a.env:3", "K");

        assess(row, SecretClassification.MOCK_OR_PLACEHOLDER);

        assertEquals(Finding.Status.SUPRESSED, row.getStatus());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, row.getAiVerificationGrade());
        assertTrue(row.isSuppressedByAi());
        assertEquals(Finding.Severity.CRITICAL, row.getSeverity());
        assertNull(row.getOriginalSeverity());
    }

    @Test
    void reassessmentAsRealSecretRestoresCritical() {
        Finding row = row(main, "a.env:3", "K");

        assess(row, SecretClassification.TEST_CREDENTIAL);
        assess(row, SecretClassification.REAL_SECRET);

        assertEquals(Finding.Severity.CRITICAL, row.getSeverity());
        assertNull(row.getOriginalSeverity());
        assertHasComment(row, "AI assessment changed — severity restored to CRITICAL");
    }

    @Test
    void reassessmentAsUncertainReopensWhatAiSuppressed() {
        Finding row = row(main, "a.env:3", "K");

        assess(row, SecretClassification.MOCK_OR_PLACEHOLDER);
        assess(row, SecretClassification.UNCERTAIN);

        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertFalse(row.isSuppressedByAi());
    }

    @Test
    void severityNeverRisesAboveTheScannerSeverity() {
        Finding row = finding(main, "a.env:3", "K", Finding.Severity.LOW);
        known(row);

        assess(row, SecretClassification.TEST_CREDENTIAL);

        assertEquals(Finding.Severity.LOW, row.getSeverity());
        assertNull(row.getOriginalSeverity());
        assertTrue(row.getComments().stream().noneMatch(comment -> comment.getMessage().contains("severity")));
    }

    @Test
    void removedRowIsNotAssessed() {
        Finding row = row(main, "a.env:3", "K");
        row.updateStatus(Finding.Status.REMOVED, null);

        int updated = assess(row, SecretClassification.TEST_CREDENTIAL);

        assertEquals(0, updated);
        assertEquals(Finding.AiVerificationGrade.NOT_VERIFIED, row.getAiVerificationGrade());
    }

    @Test
    void rowSuppressedByAPersonKeepsItsStatus() {
        Finding row = row(main, "a.env:3", "K");
        row.suppress("ACCEPTED");

        assess(row, SecretClassification.MOCK_OR_PLACEHOLDER);

        assertEquals(Finding.Status.SUPRESSED, row.getStatus());
        assertEquals(Finding.SuppressedReason.ACCEPTED, row.getSuppressedReason());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, row.getAiVerificationGrade());
        assertFalse(row.isSuppressedByAi());
    }

    @Test
    void overriddenRowGetsTheAssessmentWithoutItsEffects() {
        Finding row = row(main, "a.env:3", "K");
        row.overrideAi();

        assess(row, SecretClassification.MOCK_OR_PLACEHOLDER);

        assertEquals(Finding.Status.EXISTING, row.getStatus());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, row.getAiVerificationGrade());

        assess(row, SecretClassification.TEST_CREDENTIAL);

        assertEquals(Finding.Severity.CRITICAL, row.getSeverity());
    }

    @Test
    void featureBranchTakesTheAssessmentOfTheDefaultBranch() {
        Finding onMain = lowered(row(main, "a.env:3", "K"));
        assessedInRepo(onMain);
        Finding onFeature = finding(feature, "a.env:3", "K");

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.Severity.HIGH, onFeature.getSeverity());
        assertEquals(Finding.Severity.CRITICAL, onFeature.getOriginalSeverity());
        assertEquals("TEST_CREDENTIAL", onFeature.getAiClassification());
    }

    @Test
    void featureBranchFollowsAVerdictChangeOnTheDefaultBranch() {
        Finding onFeature = mockSuppressed(row(feature, "a.env:3", "K"));
        Finding onMain = row(main, "a.env:3", "K");
        onMain.setAiAssessment(Finding.AiVerificationGrade.TRUE_POSITIVE, 0.85, "why", "rotate", "REAL_SECRET");
        assessedInRepo(onFeature, onMain);

        scan(feature, List.of(onFeature), finding(feature, "a.env:3", "K"));

        assertEquals(Finding.Status.EXISTING, onFeature.getStatus());
        assertEquals(Finding.Severity.CRITICAL, onFeature.getSeverity());
        assertEquals("REAL_SECRET", onFeature.getAiClassification());
    }

    @Test
    void newRowOfTheSameValueTakesTheAssessmentOfItsBranch() {
        Finding first = lowered(row(main, "a.env:3", "K"));
        Finding second = lowered(row(main, "a.env:10", "K"));
        assessedInRepo(first, second);
        Finding scanned = finding(main, "a.env:7", "K");

        scan(main, List.of(first, second), scanned);

        verify(findingRepository).saveAndFlush(same(scanned));
        assertEquals(Finding.Severity.HIGH, scanned.getSeverity());
        assertEquals("TEST_CREDENTIAL", scanned.getAiClassification());
        assertEquals(Finding.Status.REMOVED, first.getStatus());
        assertEquals(Finding.Status.REMOVED, second.getStatus());
    }

    @Test
    void anotherValueGetsNoAssessment() {
        assessedInRepo(lowered(row(main, "a.env:3", "K1")));
        Finding onFeature = finding(feature, "a.env:3", "K2");

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.AiVerificationGrade.NOT_VERIFIED, onFeature.getAiVerificationGrade());
        assertEquals(Finding.Severity.CRITICAL, onFeature.getSeverity());
    }

    @Test
    void overrideOnTheDefaultBranchReachesTheFeatureBranch() {
        Finding onMain = row(main, "a.env:3", "K");
        onMain.setAiAssessment(Finding.AiVerificationGrade.FALSE_POSITIVE, 0.85, "why", "rotate", "MOCK_OR_PLACEHOLDER");
        onMain.overrideAi();
        assessedInRepo(onMain);
        Finding onFeature = row(feature, "a.env:3", "K");

        scan(feature, List.of(onFeature), finding(feature, "a.env:3", "K"));

        assertEquals(Finding.Status.EXISTING, onFeature.getStatus());
        assertEquals(Finding.Severity.CRITICAL, onFeature.getSeverity());
        assertTrue(onFeature.isAiOverriddenByUser());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, onFeature.getAiVerificationGrade());
    }

    @Test
    void overrideOnTheDefaultBranchReopensWhatAiSuppressedOnTheFeatureBranch() {
        assessedInRepo(overridden(mockSuppressed(row(main, "a.env:3", "K"))));
        Finding onFeature = mockSuppressed(row(feature, "a.env:7", "K"));

        scan(feature, List.of(onFeature), finding(feature, "a.env:7", "K"));
        scan(feature, List.of(onFeature), finding(feature, "a.env:7", "K"));

        assertEquals(Finding.Status.EXISTING, onFeature.getStatus());
        assertTrue(onFeature.isAiOverriddenByUser());
        assertFalse(onFeature.isSuppressedByAi());
        assertEquals(1, onFeature.getComments().stream()
                .filter(comment -> "Reopened: a person re-activated this secret against the AI assessment"
                        .equals(comment.getMessage()))
                .count());
    }

    @Test
    void overrideOnTheDefaultBranchLeavesAPersonsSuppressionAlone() {
        assessedInRepo(overridden(mockSuppressed(row(main, "a.env:3", "K"))));
        Finding onFeature = row(feature, "a.env:7", "K");
        onFeature.setAiAssessment(Finding.AiVerificationGrade.FALSE_POSITIVE, 0.85, "why", "rotate", "MOCK_OR_PLACEHOLDER");
        onFeature.suppress("ACCEPTED");

        scan(feature, List.of(onFeature), finding(feature, "a.env:7", "K"));

        assertEquals(Finding.Status.SUPRESSED, onFeature.getStatus());
        assertEquals(Finding.SuppressedReason.ACCEPTED, onFeature.getSuppressedReason());
        assertTrue(onFeature.isAiOverriddenByUser());
    }

    @Test
    void overrideOnTheDefaultBranchRestoresALoweredSeverityWithAComment() {
        assessedInRepo(overridden(lowered(row(main, "a.env:3", "K"))));
        Finding onFeature = lowered(row(feature, "a.env:3", "K"));

        scan(feature, List.of(onFeature), finding(feature, "a.env:3", "K"));

        assertEquals(Finding.Severity.CRITICAL, onFeature.getSeverity());
        assertNull(onFeature.getOriginalSeverity());
        assertHasComment(onFeature, "AI assessment changed — severity restored to CRITICAL");
    }

    @Test
    void rowAPersonReactivatedIsPreferredAsTheOrigin() {
        Finding reactivated = overridden(mockSuppressed(row(main, "a.env:3", "K")));
        updatedAt(reactivated, LocalDateTime.of(2026, 1, 1, 0, 0));
        Finding suppressed = mockSuppressed(row(main, "a.env:10", "K"));
        updatedAt(suppressed, LocalDateTime.of(2026, 2, 1, 0, 0));
        assessedInRepo(reactivated, suppressed);
        Finding onFeature = finding(feature, "a.env:3", "K");

        scan(feature, List.of(), onFeature);

        assertEquals(Finding.Status.NEW, onFeature.getStatus());
        assertTrue(onFeature.isAiOverriddenByUser());
    }

    @Test
    void assessmentWithoutAFingerprintDoesNotReachAnotherValuesRow() {
        Finding identified = row(main, "a.env:3", "K");
        Finding unidentified = known(new Finding(vulnerability, null, main, repo, null, "Found Secret in file a.env",
                "a.env:3", Finding.Severity.CRITICAL, Finding.Source.SECRETS));
        when(findingRepository.findByBranchAndLocationAndSourceExcludingStatus(
                main, "a.env:3", Finding.Source.SECRETS, Finding.Status.REMOVED))
                .thenReturn(List.of(identified, unidentified));

        int updated = createFindingService.saveSecretAssessment(main,
                List.of(new CreateFindingService.SecretRow(7L, null, "a.env:3")),
                new SecretAssessment(SecretClassification.MOCK_OR_PLACEHOLDER, 0.85, "why", "rotate"));

        assertEquals(1, updated);
        assertEquals(Finding.AiVerificationGrade.NOT_VERIFIED, identified.getAiVerificationGrade());
        assertEquals(Finding.AiVerificationGrade.FALSE_POSITIVE, unidentified.getAiVerificationGrade());
    }

    private static Finding overridden(Finding row) {
        row.updateStatus(Finding.Status.EXISTING, null);
        row.overrideAi();
        return row;
    }

    private static void updatedAt(Finding row, LocalDateTime when) {
        ReflectionTestUtils.setField(row, "updatedDate", when);
    }

    private int assess(Finding row, SecretClassification classification) {
        when(findingRepository.findByCodeRepoBranchAndSourceAndFingerprintIn(eq(main), eq(Finding.Source.SECRETS), any()))
                .thenReturn(List.of(row));
        return createFindingService.saveSecretAssessment(main, List.of(CreateFindingService.SecretRow.of(row)),
                new SecretAssessment(classification, 0.85, "why", "rotate"));
    }

    private void scan(CodeRepoBranch branch, List<Finding> knownOnBranch, Finding... scanned) {
        when(findingRepository.findBySourceAndCodeRepoBranchAndCodeRepo(Finding.Source.SECRETS, branch, repo))
                .thenReturn(new ArrayList<>(knownOnBranch));
        createFindingService.saveFindings(new ArrayList<>(List.of(scanned)), branch, repo, Finding.Source.SECRETS, null);
    }

    private void assessedInRepo(Finding... rows) {
        when(findingRepository.findAssessedSecretsInRepo(repo)).thenReturn(List.of(rows));
    }

    private static void assertHasComment(Finding finding, String message) {
        assertTrue(finding.getComments().stream().map(Comment::getMessage).anyMatch(message::equals),
                () -> "Missing comment: " + message);
    }

    private static Finding lowered(Finding row) {
        row.setAiAssessment(Finding.AiVerificationGrade.TRUE_POSITIVE, 0.85, "why", "rotate", "TEST_CREDENTIAL");
        row.adjustSeverity(Finding.Severity.HIGH);
        return row;
    }

    private static Finding mockSuppressed(Finding row) {
        row.setAiAssessment(Finding.AiVerificationGrade.FALSE_POSITIVE, 0.85, "why", "rotate", "MOCK_OR_PLACEHOLDER");
        row.suppressByAi();
        return row;
    }

    private Finding finding(CodeRepoBranch branch, String location, String value) {
        return finding(branch, location, value, Finding.Severity.CRITICAL);
    }

    private Finding finding(CodeRepoBranch branch, String location, String value, Finding.Severity severity) {
        Finding finding = new Finding(vulnerability, null, branch, repo, null,
                "Found Secret in file a.env. Full fingerprint: c0ffee:a.env:rule:3",
                location, severity, Finding.Source.SECRETS);
        finding.identifyBy(FindingFingerprint.ofSecret("a.env", "rule", value));
        return finding;
    }

    /** A finding the branch already has. */
    private Finding row(CodeRepoBranch branch, String location, String value) {
        return known(finding(branch, location, value));
    }

    private Finding known(Finding finding) {
        ReflectionTestUtils.setField(finding, "id", nextId++);
        finding.updateStatus(Finding.Status.EXISTING, null);
        return finding;
    }
}
