package io.mixeway.mixewayflowapi.db.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * One change of a finding's status. The rows are only ever added, so they tell what was fixed, suppressed
 * and reopened in any period. Where the finding was is copied in, so the history can be counted per
 * repository, branch or cloud subscription without loading the findings.
 */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "finding_event")
public class FindingEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "finding_id", nullable = false)
    private long findingId;

    @Column(name = "coderepo_id")
    private Long codeRepoId;

    @Column(name = "coderepo_branch_id")
    private Long codeRepoBranchId;

    @Column(name = "cloud_subscription_id")
    private Long cloudSubscriptionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Finding.Source source;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Finding.Severity severity;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", nullable = false)
    private Finding.Status fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false)
    private Finding.Status toStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "suppressed_reason")
    private Finding.SuppressedReason suppressedReason;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    public static FindingEvent of(Finding.StatusChange change) {
        Finding finding = change.finding();
        FindingEvent event = new FindingEvent();
        event.findingId = finding.getId();
        event.codeRepoId = finding.getCodeRepo() != null ? finding.getCodeRepo().getId() : null;
        event.codeRepoBranchId = finding.getCodeRepoBranch() != null ? finding.getCodeRepoBranch().getId() : null;
        event.cloudSubscriptionId = finding.getCloudSubscription() != null ? finding.getCloudSubscription().getId() : null;
        event.source = finding.getSource();
        event.severity = finding.getSeverity();
        event.fromStatus = change.from();
        event.toStatus = change.to();
        event.suppressedReason = change.suppressedReason();
        event.occurredAt = change.occurredAt();
        return event;
    }
}
