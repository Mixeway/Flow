package io.mixeway.mixewayflowapi.db.repository;

import io.mixeway.mixewayflowapi.db.entity.Criticality;
import io.mixeway.mixewayflowapi.db.entity.SlaPolicy;
import io.mixeway.mixewayflowapi.db.entity.Team;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.CrudRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface SlaPolicyRepository extends CrudRepository<SlaPolicy, Long> {

    /** The global SLA, for every asset. */
    List<SlaPolicy> findByTeamIsNullAndCriticalityIsNull();

    /** The global SLA of assets of one criticality. */
    List<SlaPolicy> findByTeamIsNullAndCriticalityIsNotNull();

    @Query("SELECT p FROM SlaPolicy p JOIN FETCH p.team WHERE p.team IN :teams")
    List<SlaPolicy> findByTeamIn(@Param("teams") Collection<Team> teams);

    /** Removes at once, so that new rules of the same severities can be saved right after. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM SlaPolicy p WHERE p.team IS NULL AND p.criticality IS NULL")
    void deleteGlobal();

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM SlaPolicy p WHERE p.team IS NULL AND p.criticality = :criticality")
    void deleteForCriticality(@Param("criticality") Criticality criticality);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM SlaPolicy p WHERE p.team = :team")
    void deleteByTeam(@Param("team") Team team);
}
