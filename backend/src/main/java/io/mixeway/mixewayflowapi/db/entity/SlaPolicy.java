package io.mixeway.mixewayflowapi.db.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Days within which a finding of a severity is to be fixed, and how many days before that it is at risk.
 * A row without a team is the global SLA; a team's row overrides it for that team.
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

    public SlaPolicy(Team team, Finding.Severity severity, int days, int atRiskDays) {
        this.team = team;
        this.severity = severity;
        this.days = days;
        this.atRiskDays = atRiskDays;
    }
}
