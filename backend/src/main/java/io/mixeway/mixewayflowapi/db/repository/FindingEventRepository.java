package io.mixeway.mixewayflowapi.db.repository;

import io.mixeway.mixewayflowapi.db.entity.FindingEvent;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface FindingEventRepository extends CrudRepository<FindingEvent, Long> {

    List<FindingEvent> findByFindingIdOrderByOccurredAtAscIdAsc(long findingId);

    /**
     * Records the suppression of every finding of the vulnerability at the location in the repository that is
     * not suppressed yet, for a bulk update that bypasses the findings themselves. Call it right before that
     * update, which makes the same choice of findings.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
        INSERT INTO finding_event (finding_id, coderepo_id, coderepo_branch_id, cloud_subscription_id, source,
                                   severity, from_status, to_status, suppressed_reason, occurred_at)
        SELECT f.id, f.coderepo_id, f.coderepo_branch_id, f.cloud_subscription_id, f.source,
               f.severity, f.status, 'SUPRESSED', :reason, CURRENT_TIMESTAMP
          FROM finding f
         WHERE f.coderepo_id = :repoId
           AND f.vulnerability_id = :vulnId
           AND f.location = :location
           AND f.status <> 'SUPRESSED'
        """, nativeQuery = true)
    int recordBulkSuppression(@Param("repoId") Long repoId,
                              @Param("vulnId") Long vulnId,
                              @Param("location") String location,
                              @Param("reason") String reason);
}
