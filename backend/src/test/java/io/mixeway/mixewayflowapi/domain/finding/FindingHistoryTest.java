package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.config.TestConfig;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.FindingEvent;
import io.mixeway.mixewayflowapi.db.repository.FindingEventRepository;
import io.mixeway.mixewayflowapi.db.repository.FindingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every change of a finding's status is kept, whether it goes through the finding or through a bulk update.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class FindingHistoryTest {

    /** An open SAST finding on the default branch of the fixture repository fortifymixer. */
    private static final long FINDING_ID = 20L;

    @Autowired
    private FindingRepository findingRepository;
    @Autowired
    private FindingEventRepository findingEventRepository;
    @Autowired
    private UpdateFindingService updateFindingService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void savedStatusChangesAreKeptInOrder() {
        Finding finding = findingRepository.findById(FINDING_ID).orElseThrow();
        Finding.Status initial = finding.getStatus();

        finding.updateStatus(Finding.Status.REMOVED, null);
        findingRepository.save(finding);
        finding.updateStatus(Finding.Status.EXISTING, null);
        findingRepository.save(finding);

        List<FindingEvent> events = findingEventRepository.findByFindingIdOrderByOccurredAtAscIdAsc(FINDING_ID);
        assertEquals(List.of(Finding.Status.REMOVED, Finding.Status.EXISTING),
                events.stream().map(FindingEvent::getToStatus).toList());
        FindingEvent fixed = events.get(0);
        assertEquals(initial, fixed.getFromStatus());
        assertEquals(finding.getCodeRepo().getId(), fixed.getCodeRepoId());
        assertEquals(finding.getCodeRepoBranch().getId(), fixed.getCodeRepoBranchId());
        assertEquals(finding.getSource(), fixed.getSource());
        assertEquals(finding.getSeverity(), fixed.getSeverity());

        Finding reopened = findingRepository.findById(FINDING_ID).orElseThrow();
        assertNull(reopened.getResolvedAt());
        assertEquals(1, reopened.getReopenCount());
    }

    @Test
    void suppressionAcrossBranchesIsKeptForEveryFindingItSuppresses() {
        Finding finding = findingRepository.findById(FINDING_ID).orElseThrow();
        long repoId = finding.getCodeRepo().getId();
        long vulnId = finding.getVulnerability().getId();
        String location = finding.getLocation();
        List<Long> toSuppress = jdbcTemplate.queryForList(
                "SELECT id FROM finding WHERE coderepo_id = ? AND vulnerability_id = ? AND location = ? AND status <> 'SUPRESSED'",
                Long.class, repoId, vulnId, location);
        assertFalse(toSuppress.isEmpty());

        updateFindingService.suppressFindingAcrossBranches(finding, repoId, location, vulnId, "FALSE_POSITIVE");

        for (Long id : toSuppress) {
            List<FindingEvent> events = findingEventRepository.findByFindingIdOrderByOccurredAtAscIdAsc(id);
            assertEquals(1, events.size(), "One suppression recorded for finding " + id);
            assertEquals(Finding.Status.SUPRESSED, events.get(0).getToStatus());
            assertEquals(Finding.SuppressedReason.FALSE_POSITIVE, events.get(0).getSuppressedReason());
        }
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM finding WHERE coderepo_id = ? AND vulnerability_id = ? AND location = ? AND suppressed_at IS NULL",
                Long.class, repoId, vulnId, location));
    }
}
