package io.mixeway.mixewayflowapi.db.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.ToString;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.springframework.data.domain.AfterDomainEventPublication;
import org.springframework.data.domain.DomainEvents;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Entity
@Getter
@ToString(onlyExplicitlyIncluded = true)
@EqualsAndHashCode(onlyExplicitlyIncluded = true)
@RequiredArgsConstructor
@Table(name = "finding")
public final class Finding {

    public enum Severity {
        CRITICAL, HIGH, MEDIUM, LOW, INFO
    }

    public enum Status {
        NEW, EXISTING, SUPRESSED, REMOVED
    }

    public enum SuppressedReason {
        WONT_FIX, FALSE_POSITIVE, ACCEPTED
    }

    public enum AiVerificationGrade {
        TRUE_POSITIVE, FALSE_POSITIVE, UNCERTAIN, NOT_VERIFIED
    }

    public enum Source {
        IAC, SECRETS, SAST, SCA, CLOUD_SCANNER, DAST, GITLAB_SCANNER, CLOUD_ISSUE
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @EqualsAndHashCode.Include
    @ToString.Include
    private final long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "vulnerability_id", nullable = false)
    @ToString.Exclude
    private final Vulnerability vulnerability;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "component_id")
    @ToString.Exclude
    private final Component component;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "coderepo_branch_id")
    @ToString.Exclude
    private final CodeRepoBranch codeRepoBranch;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "coderepo_id")
    @ToString.Exclude
    private final CodeRepo codeRepo;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cloud_subscription_id")
    @ToString.Exclude
    private final CloudSubscription cloudSubscription;

    @Column(columnDefinition = "TEXT")
    private String explanation;

    @Column(length = 200, nullable = false)
    @ToString.Include
    private String location;

    /**
     * Identifies what was flagged independently of the line it is on, so the finding is still
     * recognised after it moves within its file. Null when the source gives nothing to identify it by.
     */
    @Column(length = 64)
    private String fingerprint;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @ToString.Include
    private final Severity severity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @ToString.Include
    private Status status;

    @Enumerated(EnumType.STRING)
    @ToString.Include
    private SuppressedReason suppressedReason;

    /**
     * Date until which the finding stays suppressed (exclusive). Null means the suppression is indefinite.
     */
    @Column(name = "suppressed_until")
    private LocalDate suppressedUntil;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @ToString.Include
    private final Source source;

    @Enumerated(EnumType.STRING)
    @Column(name = "ai_verification_grade", length = 20)
    private AiVerificationGrade aiVerificationGrade = AiVerificationGrade.NOT_VERIFIED;

    @Column(name = "ai_verification_confidence")
    private Double aiVerificationConfidence;

    @Column(name = "ai_verification_reasoning", columnDefinition = "TEXT")
    private String aiVerificationReasoning;

    @Column(name = "ai_verification_recommendation", columnDefinition = "TEXT")
    private String aiVerificationRecommendation;

    @CreationTimestamp
    @Column(name = "inserted_date", nullable = false, updatable = false)
    private LocalDateTime insertedDate;

    @UpdateTimestamp
    @Column(name = "updated_date", nullable = false)
    private LocalDateTime updatedDate;

    @Column(name = "jira_ticket_key", length = 50)
    private String jiraTicketKey;

    /** When the finding stopped being reported by the scans; cleared when it comes back. */
    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    /** When the finding was suppressed; cleared when the suppression is lifted. */
    @Column(name = "suppressed_at")
    private LocalDateTime suppressedAt;

    /** When a scan last reported the finding. */
    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;

    /** How many times the finding came back after it had been fixed. */
    @Column(name = "reopen_count", nullable = false)
    private int reopenCount;

    /** Status changes not yet published; the repository publishes them when the finding is saved. */
    @Transient
    @Getter(AccessLevel.NONE)
    private final List<StatusChange> statusChanges = new ArrayList<>();

    @OneToMany(mappedBy = "finding", cascade = CascadeType.ALL, orphanRemoval = true)
    @ToString.Exclude
    private final List<Comment> comments = new ArrayList<>();

    // Default constructor for JPA
    protected Finding() {
        this.id = 0;
        this.vulnerability = null;
        this.component = null;
        this.codeRepoBranch = null;
        this.codeRepo = null;
        this.cloudSubscription = null;
        this.explanation = null;
        this.location = null;
        this.severity = null;
        this.status = Status.NEW;
        this.source = null;
    }

    public void addComment(Comment comment) {
        comments.add(comment);
    }
    public void removeComment(Comment comment) {
        comments.remove(comment);
    }

    // Public constructor for creating new instances
    public Finding(Vulnerability vulnerability, Component component, CodeRepoBranch codeRepoBranch, CodeRepo codeRepo, CloudSubscription cloudSubscription, String explanation, String location, Severity severity, Source source) {
        this.id = 0;
        this.vulnerability = vulnerability;
        this.component = component;
        this.codeRepoBranch = codeRepoBranch;
        this.codeRepo = codeRepo;
        this.cloudSubscription = cloudSubscription;
        this.explanation = explanation;
        this.location = location;
        this.severity = severity;
        this.status = Status.NEW;
        this.source = source;
    }

    // Method to update status and suppressed reason
    public void updateStatus(Status newStatus, SuppressedReason suppressedReason) {
        updateStatus(newStatus, suppressedReason, null);
    }

    public void updateStatus(Status newStatus, SuppressedReason suppressedReason, LocalDate suppressedUntil) {
        if (newStatus == Status.SUPRESSED && suppressedReason == null) {
            throw new IllegalArgumentException("SuppressedReason must be set if status is SUPRESSED");
        }
        if (newStatus != Status.SUPRESSED) {
            this.suppressedReason = null;
            this.suppressedUntil = null;
        } else {
            this.suppressedReason = suppressedReason;
            this.suppressedUntil = suppressedUntil;
        }
        changeStatus(newStatus);
    }

    /**
     * Every status change goes through here, so the finding always knows when it was fixed, suppressed or
     * came back, and each change is published as a {@link StatusChange} when the finding is saved.
     */
    private void changeStatus(Status newStatus) {
        Status previous = this.status;
        this.status = newStatus;
        if (previous == newStatus) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        if (previous == Status.REMOVED) {
            this.resolvedAt = null;
            this.reopenCount++;
        }
        if (previous == Status.SUPRESSED) {
            this.suppressedAt = null;
        }
        if (newStatus == Status.REMOVED) {
            this.resolvedAt = now;
        }
        if (newStatus == Status.SUPRESSED) {
            this.suppressedAt = now;
        }
        statusChanges.add(new StatusChange(this, previous, newStatus,
                newStatus == Status.SUPRESSED ? suppressedReason : null, now));
    }

    @DomainEvents
    List<StatusChange> statusChanges() {
        return List.copyOf(statusChanges);
    }

    @AfterDomainEventPublication
    void clearStatusChanges() {
        statusChanges.clear();
    }

    @PrePersist
    protected void onCreate() {
        if (this.lastSeenAt == null) {
            this.lastSeenAt = LocalDateTime.now();
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedDate = LocalDateTime.now();
    }

    public void suppress(String reason){
        suppress(reason, null);
    }

    public void suppress(String reason, LocalDate suppressedUntil){
        Arrays.stream(SuppressedReason.values())
                .filter(suppressedReason -> suppressedReason.toString().equals(reason))
                .findFirst()
                .ifPresent(suppressedReason -> {
                    this.suppressedReason = suppressedReason;
                    changeStatus(Status.SUPRESSED);
                });
        if (this.status == Status.SUPRESSED) {
            this.suppressedUntil = suppressedUntil;
        }
    }
    public void identifyBy(String fingerprint) {
        if (fingerprint != null) {
            this.fingerprint = fingerprint;
        }
    }

    /** The finding is the same, the code it flags has moved to another line of the file. */
    public void relocate(String location, String explanation) {
        this.location = location;
        if (explanation != null) {
            this.explanation = explanation;
        }
    }

    public void noteFindingDetected() {
        this.updatedDate = LocalDateTime.now();
        this.lastSeenAt = this.updatedDate;
    }

    public void setJiraTicketKey(String jiraTicketKey) {
        this.jiraTicketKey = jiraTicketKey;
    }

    public void setAiVerification(AiVerificationGrade grade, Double confidence, String reasoning, String recommendation) {
        this.aiVerificationGrade = grade;
        this.aiVerificationConfidence = confidence;
        this.aiVerificationReasoning = reasoning;
        this.aiVerificationRecommendation = recommendation;
    }

    public void copyAiVerificationFrom(Finding finding) {
        if (finding.getAiVerificationGrade() == null || finding.getAiVerificationGrade() == AiVerificationGrade.NOT_VERIFIED) {
            return;
        }
        this.aiVerificationGrade = finding.getAiVerificationGrade();
        this.aiVerificationConfidence = finding.getAiVerificationConfidence();
        this.aiVerificationReasoning = finding.getAiVerificationReasoning();
        this.aiVerificationRecommendation = finding.getAiVerificationRecommendation();
    }


    /** A change of the finding's status, recorded when the finding is saved. */
    public record StatusChange(Finding finding, Status from, Status to, SuppressedReason suppressedReason,
                               LocalDateTime occurredAt) {
    }
}
