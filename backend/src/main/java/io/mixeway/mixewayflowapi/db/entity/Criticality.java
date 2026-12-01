package io.mixeway.mixewayflowapi.db.entity;

/**
 * How much a repository or cloud subscription matters to the business. It weighs the risk score of its findings
 * (HIGH twice, LOW half) and may give it its own SLA.
 */
public enum Criticality {
    HIGH, NORMAL, LOW
}
