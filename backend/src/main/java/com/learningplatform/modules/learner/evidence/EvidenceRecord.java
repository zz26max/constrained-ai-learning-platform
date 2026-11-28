package com.learningplatform.modules.learner.evidence;

import java.time.Instant;

/**
 * answer_evidence 的最小读取视图（只读）。
 *
 * <p>时间语义（三者不可混用）：
 * <ul>
 *   <li>{@code attemptAt}：{@code assignment_checks.created_at}，即代码快照/提交时刻，
 *       是当前系统能证明的<b>有效作答时间</b></li>
 *   <li>{@code occurredAt}：{@code answer_evidence.occurred_at}，证据写入时间</li>
 *   <li>{@code resolvedAt}：证据对账完成时间</li>
 * </ul>
 * 辅导是否先于作答，必须与 {@code attemptAt} 比较，而不是与证据写入时间比较。
 */
public record EvidenceRecord(
        String evidenceId,
        String studentId,
        String offeringId,
        String knowledgePointId,
        String assignmentId,
        int workspaceRevision,
        String outcome,
        String independence,
        String basis,
        int hintLevel,
        String evidenceQuality,
        boolean currentSlot,
        Instant attemptAt,
        Instant occurredAt,
        Instant resolvedAt) {

    public static final String CORRECT = "correct";
    public static final String WRONG = "wrong";

    public boolean graded() {
        return CORRECT.equals(outcome) || WRONG.equals(outcome);
    }

    public boolean correct() {
        return CORRECT.equals(outcome);
    }

    public boolean wrong() {
        return WRONG.equals(outcome);
    }

    /** 证据最早可被使用者看到的时间。 */
    public Instant availableAt() {
        if (resolvedAt == null) {
            return occurredAt;
        }
        return resolvedAt.isAfter(occurredAt) ? resolvedAt : occurredAt;
    }
}