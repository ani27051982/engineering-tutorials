package com.tutorials.payments.risk;

/**
 * The risk service's answer and how long it took.
 *
 * @param decision      approve, review or decline
 * @param score         0 (safe) to 100 (fraud)
 * @param latencyMicros time the service needed to answer
 *
 * @author Animesh Kumar Dubey
 */
public record RiskVerdict(RiskDecision decision, int score, long latencyMicros) {
}
