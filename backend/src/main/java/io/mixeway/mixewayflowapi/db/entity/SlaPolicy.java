package io.mixeway.mixewayflowapi.db.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Days within which a finding of a severity is to be fixed, and how many days before that it is at risk.
 * A row without a team is the global SLA, for every asset or for those of one criticality; a team's row overrides
 * both for that team.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "sla_policy")
public class SlaPolicy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "team_id")
    private Team team;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Finding.Severity severity;

    @Column(nullable = false)
    private int days;

    @Column(name = "at_risk_days", nullable = false)
    private int atRiskDays;

    /** Global rows only: the criticality of the assets the row holds for; null for every asset. */
    @Enumerated(EnumType.STRING)
    @Column(name = "criticality")
    private Criticality criticality;

    public SlaPolicy(Team team, Finding.Severity severity, int days, int atRiskDays) {
        this(team, null, severity, days, atRiskDays);
    }

    public SlaPolicy(Team team, Criticality criticality, Finding.Severity severity, int days, int atRiskDays) {
        this.team = team;
        this.criticality = criticality;
        this.severity = severity;
        this.days = days;
        this.atRiskDays = atRiskDays;
    }
}
