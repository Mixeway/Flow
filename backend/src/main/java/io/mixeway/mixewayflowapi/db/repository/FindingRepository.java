package io.mixeway.mixewayflowapi.db.repository;

import io.mixeway.mixewayflowapi.api.coderepo.dto.VulnStatsResponseDto;
import io.mixeway.mixewayflowapi.api.teamfindings.dto.TeamVulnStatsResponseDto;
import io.mixeway.mixewayflowapi.db.entity.*;
import io.mixeway.mixewayflowapi.db.projection.ItemProjection;
import io.mixeway.mixewayflowapi.db.projection.RemovedVulnerabilityProjection;
import io.mixeway.mixewayflowapi.db.projection.ReviewedVulnerabilityProjection;
import io.mixeway.mixewayflowapi.db.projection.SuppressedFindingProjection;
import org.aspectj.apache.bcel.classfile.Code;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Repository
public interface FindingRepository extends JpaRepository<Finding, Long> {
    List<Finding> findBySourceAndCloudSubscription(Finding.Source source, CloudSubscription cloudSubscription);
    List<Finding> findBySourceAndCodeRepoBranchAndCodeRepo(Finding.Source source, CodeRepoBranch codeRepoBranch, CodeRepo codeRepo);

    @EntityGraph(attributePaths = {"vulnerability"})
    @Query("SELECT f FROM Finding f WHERE f.source = :source AND f.codeRepo = :codeRepo "
            + "AND f.codeRepoBranch = :codeRepoBranch AND f.status IN :statuses")
    List<Finding> findBySourceAndCodeRepoAndCodeRepoBranchAndStatusIn(
            @Param("source") Finding.Source source,
            @Param("codeRepo") CodeRepo codeRepo,
            @Param("codeRepoBranch") CodeRepoBranch codeRepoBranch,
            @Param("statuses") Collection<Finding.Status> statuses);
    List<Finding> findBySourceAndCodeRepo(Finding.Source source, CodeRepo codeRepo);
    List<Finding> findByCloudSubscriptionAndSource(CloudSubscription cloudSubscription, Finding.Source source);
    List<Finding> findByCloudSubscription(CloudSubscription cloudSubscription);
    List<Finding> findByCodeRepoAndCodeRepoBranchAndSeverityAndStatusInAndSource(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, Finding.Severity severity, Collection<Finding.Status> statuses, Finding.Source source);
    List<Finding> findByCodeRepoAndCodeRepoBranchAndStatusIn(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch, Collection<Finding.Status> statuses);


    @Query("SELECT new io.mixeway.mixewayflowapi.api.coderepo.dto.VulnStatsResponseDto("
            + "SUM(CASE WHEN f.source = 'SAST' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'IAC' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'SCA' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'SECRETS' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'GITLAB_SCANNER' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'DAST' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END)) "
            + "FROM Finding f WHERE f.codeRepo.id = :codeRepo")
    VulnStatsResponseDto countFindingsBySource(@Param("codeRepo") Long codeRepo);

    @Query("SELECT new io.mixeway.mixewayflowapi.api.teamfindings.dto.TeamVulnStatsResponseDto("
            + "SUM(CASE WHEN f.source = 'SAST' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'IAC' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'SCA' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'SECRETS' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'GITLAB_SCANNER' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'CLOUD_SCANNER' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END), "
            + "SUM(CASE WHEN f.source = 'DAST' AND (f.status = 'NEW' OR f.status = 'EXISTING') THEN 1 ELSE 0 END)) "
            + "FROM Finding f WHERE f.codeRepo.id IN :codeRepoIds OR f.cloudSubscription.id IN :cloudSubscriptionIds")
    TeamVulnStatsResponseDto countFindingsByTeam(@Param("codeRepoIds") List<Long> codeRepoIds, @Param("cloudSubscriptionIds") List<Long> cloudSubscriptionIds);


    @EntityGraph(attributePaths = {"vulnerability"})
    List<Finding> findByCodeRepoAndCodeRepoBranch(CodeRepo codeRepo, CodeRepoBranch codeRepoBranch);
    List<Finding> findByVulnerability(Vulnerability vulnerability);

    Long countAllByCodeRepoInAndStatusIn(List<CodeRepo> codeRepos, List<String> status);

    @Query(value = """
        SELECT v.name AS name, c.name AS repositoryUrl, f.updated_date AS dateDeleted, c.id as codeRepoId
        FROM finding f
        JOIN vulnerability v ON f.vulnerability_id = v.id
        JOIN coderepo c ON f.coderepo_id = c.id
        WHERE f.status = 'REMOVED'
          AND f.coderepo_id IN (:coderepoIds)
        ORDER BY f.updated_date DESC
        LIMIT 10
        """, nativeQuery = true)
    List<RemovedVulnerabilityProjection> findTop10RemovedFindingsByCoderepoIds(@Param("coderepoIds") List<Long> coderepoIds);

    @Query(value = """
        SELECT v.name AS name, c.name AS repositoryUrl, f.suppressed_reason AS status, c.id as codeRepoId
        FROM finding f
        JOIN vulnerability v ON f.vulnerability_id = v.id
        JOIN coderepo c ON f.coderepo_id = c.id
        WHERE f.status = 'SUPRESSED'
          AND f.coderepo_id IN (:coderepoIds)
        ORDER BY f.updated_date DESC
        LIMIT 10
        """, nativeQuery = true)
    List<ReviewedVulnerabilityProjection> findTop10SuppressedFindingsByCoderepoIds(@Param("coderepoIds") List<Long> coderepoIds);

    List<Finding> findByVulnerabilityAndCodeRepoIn(Vulnerability vulnerability, List<CodeRepo> byTeam);

    List<Finding> findByCodeRepoAndVulnerability(CodeRepo codeRepo, Vulnerability vulnerability);
    boolean existsByCodeRepoBranch(CodeRepoBranch codeRepoBranch);

    @Query("SELECT f FROM Finding f WHERE f.codeRepoBranch = :branch AND f.location = :location AND f.source = :source AND f.status <> :removedStatus")
    List<Finding> findByBranchAndLocationAndSourceExcludingStatus(
            @Param("branch") CodeRepoBranch branch,
            @Param("location") String location,
            @Param("source") Finding.Source source,
            @Param("removedStatus") Finding.Status removedStatus);

    @Modifying
    @Transactional
    @Query("UPDATE Finding f SET " +
           "f.aiVerificationGrade = :grade, " +
           "f.aiVerificationConfidence = :confidence, " +
           "f.aiVerificationReasoning = :reasoning, " +
           "f.aiVerificationRecommendation = :recommendation " +
           "WHERE f.source = :source " +
           "AND f.codeRepoBranch = :branch " +
           "AND f.location = :location " +
           "AND f.status <> :removedStatus")
    int updateAiVerificationForSastFinding(
            @Param("branch") CodeRepoBranch branch,
            @Param("location") String location,
            @Param("source") Finding.Source source,
            @Param("removedStatus") Finding.Status removedStatus,
            @Param("grade") Finding.AiVerificationGrade grade,
            @Param("confidence") Double confidence,
            @Param("reasoning") String reasoning,
            @Param("recommendation") String recommendation);

    @Query("SELECT f FROM Finding f WHERE f.codeRepo = :codeRepo AND f.vulnerability.name = :vulnerabilityName AND f.codeRepoBranch = :codeRepoBranch AND f.location = :location")
    List<Finding> findByCodeRepoAndVulnerabilityNameAndBranchAndLocation(
            @Param("codeRepo") CodeRepo codeRepo,
            @Param("vulnerabilityName") String vulnerabilityName,
            @Param("codeRepoBranch") CodeRepoBranch codeRepoBranch,
            @Param("location") String location
    );

    @Query(value = "SELECT * FROM combined_items_view WHERE coderepo_id IN (:coderepoIds)", nativeQuery = true)
    List<ItemProjection> findCombinedItems(@Param("coderepoIds") List<Long> coderepoIds);

    @Query(value = "SELECT * FROM combined_items_view", nativeQuery = true)
    List<ItemProjection> findCombinedItemsForAdmin();

    @Query("SELECT f FROM Finding f " +
           "JOIN f.vulnerability v " +
           "JOIN f.codeRepo cr " +
           "JOIN f.codeRepoBranch b " +
           "WHERE f.codeRepo IN :codeRepos " +
           "AND (:severity IS NULL OR f.severity = :severity) " +
           "AND (:source IS NULL OR f.source = :source) " +
           "AND (:status IS NULL OR f.status = :status) " +
           "AND (:epss IS NULL OR v.epss >= :epss) " +
           "AND (:kev IS NULL OR v.exploitExists = :kev) " +
           "AND (:name IS NULL OR LOWER(v.name) = :name) " +
           "AND b = cr.defaultBranch")
    Page<Finding> findByCodeReposPageable(@Param("codeRepos") List<CodeRepo> codeRepos, Pageable pageable, @Param("severity") Finding.Severity severity, @Param("source") Finding.Source source, @Param("status") Finding.Status status, @Param("epss") BigDecimal epss, @Param("kev") Boolean exploitExists, @Param("name") String name);

    @Query("SELECT f FROM Finding f " +
           "JOIN f.vulnerability v " +
           "WHERE f.cloudSubscription IN :cloudSubscriptions " +
           "AND (:severity IS NULL OR f.severity = :severity) " +
           "AND (:source IS NULL OR f.source = :source) " +
           "AND (:status IS NULL OR f.status = :status) " +
           "AND (:epss IS NULL OR v.epss >= :epss) " +
           "AND (:kev IS NULL OR v.exploitExists = :kev) " +
           "AND (:name IS NULL OR LOWER(v.name) = :name)")
    Page<Finding> findByCloudSubscriptionsPageable(@Param("cloudSubscriptions") List<CloudSubscription> cloudSubscriptions, Pageable pageable, @Param("severity") Finding.Severity severity, @Param("source") Finding.Source source, @Param("status") Finding.Status status, @Param("epss") BigDecimal epss, @Param("kev") Boolean exploitExists, @Param("name") String name);

    List<Finding> findAllByCodeRepoAndVulnerabilityAndLocation(CodeRepo repo,
                                                               Vulnerability vuln,
                                                               String location);

    boolean existsByCodeRepoAndVulnerabilityAndLocationAndStatus(CodeRepo codeRepo,
                                                                 Vulnerability vulnerability,
                                                                 String location,
                                                                 Finding.Status status);

    Finding findFirstByCodeRepoAndVulnerabilityAndLocationAndStatus(CodeRepo codeRepo,
                                                                    Vulnerability vulnerability,
                                                                    String location,
                                                                    Finding.Status status);

    /**
     * Every suppression currently in force in the repository, on any branch.
     */
    @Query("""
    select f.vulnerability.id as vulnerabilityId,
           f.location as location,
           f.fingerprint as fingerprint,
           f.suppressedReason as suppressedReason,
           f.suppressedUntil as suppressedUntil,
           f.suppressedByAi as suppressedByAi
      from Finding f
     where f.codeRepo = :codeRepo
       and f.status = io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED
       and f.suppressedReason is not null
     order by f.id
""")
    List<SuppressedFindingProjection> findSuppressedInRepo(@Param("codeRepo") CodeRepo codeRepo);

    List<Finding> findByCodeRepoBranchAndSourceAndFingerprintIn(CodeRepoBranch codeRepoBranch, Finding.Source source,
                                                               Collection<String> fingerprints);

    /**
     * Every secret finding of one value in the repository, on any branch, in any file and of any status. A row not
     * scanned since value fingerprints exist is found by its fingerprint, which holds for one file only.
     */
    @Query("""
    select f from Finding f
     where f.codeRepo = :codeRepo
       and f.source = io.mixeway.mixewayflowapi.db.entity.Finding.Source.SECRETS
       and (f.fingerprint = :fingerprint or f.valueFingerprint = :valueFingerprint)
     order by f.id
""")
    List<Finding> findSecretsOfValue(@Param("codeRepo") CodeRepo codeRepo, @Param("fingerprint") String fingerprint,
                                     @Param("valueFingerprint") String valueFingerprint);

    /** Every secret finding of the repository that carries an AI assessment, on any branch. */
    @Query("""
    select f from Finding f
     where f.codeRepo = :codeRepo
       and f.source = io.mixeway.mixewayflowapi.db.entity.Finding.Source.SECRETS
       and f.fingerprint is not null
       and f.aiVerificationGrade <> io.mixeway.mixewayflowapi.db.entity.Finding.AiVerificationGrade.NOT_VERIFIED
     order by f.id
""")
    List<Finding> findAssessedSecretsInRepo(@Param("codeRepo") CodeRepo codeRepo);

    /**
     * Suppressed findings of the same vulnerability with an identical explanation (for SAST and IaC
     * that is the flagged code), wherever in the repository they are.
     */
    @Query("""
    select f from Finding f
     where f.codeRepo = :codeRepo
       and f.vulnerability = :vulnerability
       and f.source = :source
       and f.explanation = :explanation
       and f.status = io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED
       and f.suppressedReason is not null
     order by f.id
""")
    List<Finding> findSuppressedWithSameExplanation(@Param("codeRepo") CodeRepo codeRepo,
                                                    @Param("vulnerability") Vulnerability vulnerability,
                                                    @Param("source") Finding.Source source,
                                                    @Param("explanation") String explanation);

    /** Every finding a JIRA ticket was created for. */
    List<Finding> findByJiraTicketKey(String jiraTicketKey);

    void deleteByCodeRepo(CodeRepo codeRepo);

    /** Bulk delete used by the admin repository management endpoint. finding_event rows follow the foreign key. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Finding f WHERE f.codeRepo.id = :repoId")
    void deleteByCodeRepoId(@Param("repoId") Long repoId);

    /** Open findings on the default branch of each repository, by scanner, most findings first. */
    @Query(value = """
        SELECT
            cr.id   AS repo_id,
            cr.name AS repo_name,
            t.name  AS team_name,
            SUM(CASE WHEN f.source = 'SAST'           THEN 1 ELSE 0 END) AS sast,
            SUM(CASE WHEN f.source = 'SCA'            THEN 1 ELSE 0 END) AS sca,
            SUM(CASE WHEN f.source = 'IAC'            THEN 1 ELSE 0 END) AS iac,
            SUM(CASE WHEN f.source = 'SECRETS'        THEN 1 ELSE 0 END) AS secrets,
            SUM(CASE WHEN f.source = 'DAST'           THEN 1 ELSE 0 END) AS dast,
            SUM(CASE WHEN f.source = 'GITLAB_SCANNER' THEN 1 ELSE 0 END) AS gitlab,
            SUM(CASE WHEN f.severity IN ('CRITICAL','HIGH') THEN 1 ELSE 0 END) AS urgent,
            SUM(CASE WHEN f.severity = 'MEDIUM'             THEN 1 ELSE 0 END) AS notable,
            COUNT(*) AS total
        FROM finding f
        JOIN coderepo cr ON f.coderepo_id = cr.id
                        AND f.coderepo_branch_id = cr.default_branch_id
        JOIN team t      ON cr.team_id    = t.id
        WHERE f.status IN ('NEW','EXISTING')
          AND f.coderepo_id IN (:repoIds)
        GROUP BY cr.id, cr.name, t.name
        ORDER BY total DESC
        LIMIT :lim
        """, nativeQuery = true)
    List<Object[]> findTopReposDetailed(@Param("repoIds") List<Long> repoIds,
                                        @Param("lim") int lim);

    /** The vulnerabilities a scanner reports most often among open findings on the repositories' default branches. */
    @Query(value = """
        SELECT
            v.id       AS vuln_id,
            v.name     AS vuln_name,
            v.severity AS severity,
            COUNT(*)   AS cnt
        FROM finding f
        JOIN vulnerability v ON f.vulnerability_id = v.id
        JOIN coderepo cr     ON f.coderepo_id = cr.id
                            AND f.coderepo_branch_id = cr.default_branch_id
        WHERE f.status IN ('NEW','EXISTING')
          AND f.source = :source
          AND f.coderepo_id IN (:repoIds)
        GROUP BY v.id, v.name, v.severity
        ORDER BY cnt DESC
        LIMIT :lim
        """, nativeQuery = true)
    List<Object[]> findTopVulnerabilitiesBySource(@Param("repoIds") List<Long> repoIds,
                                                  @Param("source") String source,
                                                  @Param("lim") int lim);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
    update Finding f
       set f.status = io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED,
           f.suppressedReason = :reason,
           f.suppressedUntil = :suppressedUntil,
           f.suppressedAt = CURRENT_TIMESTAMP,
           f.suppressedByAi = false
     where f.codeRepo.id = :repoId
       and f.vulnerability.id = :vulnId
       and f.location = :location
       and f.status <> io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED
""")
    int bulkSuppressInRepoForSameVulnAndLocation(@Param("repoId") Long repoId,
                                                 @Param("vulnId") Long vulnId,
                                                 @Param("location") String location,
                                                 @Param("reason") Finding.SuppressedReason reason,
                                                 @Param("suppressedUntil") LocalDate suppressedUntil);

    /**
     * A person's repository-wide suppression takes over the rows the AI had suppressed. Their status does not
     * change, so neither does the date they were suppressed.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
    update Finding f
       set f.suppressedReason = :reason,
           f.suppressedUntil = :suppressedUntil,
           f.suppressedByAi = false
     where f.codeRepo.id = :repoId
       and f.vulnerability.id = :vulnId
       and f.location = :location
       and f.status = io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED
       and f.suppressedByAi = true
""")
    int takeOverAiSuppressionsInRepo(@Param("repoId") Long repoId,
                                     @Param("vulnId") Long vulnId,
                                     @Param("location") String location,
                                     @Param("reason") Finding.SuppressedReason reason,
                                     @Param("suppressedUntil") LocalDate suppressedUntil);

    List<Finding> findByStatusAndSuppressedUntilLessThanEqual(Finding.Status status, LocalDate date);

    @Query("""
    select f from Finding f
     where f.codeRepo.id = :repoId
       and f.vulnerability.id = :vulnId
       and f.location = :location
       and f.status <> io.mixeway.mixewayflowapi.db.entity.Finding.Status.SUPRESSED
       and f.jiraTicketKey is not null
       and f.jiraTicketKey <> ''
""")
    List<Finding> findToSuppressWithJiraTicket(@Param("repoId") Long repoId,
                                               @Param("vulnId") Long vulnId,
                                               @Param("location") String location);

    /** Branches on which the vulnerability at that location is still open (new or existing). */
    @Query("""
    select distinct f.codeRepoBranch.id from Finding f
     where f.codeRepo.id = :repoId
       and f.vulnerability.id = :vulnId
       and f.location = :location
       and f.status in (io.mixeway.mixewayflowapi.db.entity.Finding.Status.NEW,
                        io.mixeway.mixewayflowapi.db.entity.Finding.Status.EXISTING)
""")
    List<Long> findBranchIdsWithOpenFinding(@Param("repoId") Long repoId,
                                            @Param("vulnId") Long vulnId,
                                            @Param("location") String location);
}



