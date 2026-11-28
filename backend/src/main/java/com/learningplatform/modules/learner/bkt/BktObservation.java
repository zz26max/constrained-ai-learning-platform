package com.learningplatform.modules.learner.bkt;

import java.time.Instant;
import java.util.Objects;

/**
 * 一次有效学习观测（判题结果 + 独立性分组）。
 *
 * <p>{@code hinted=false} 表示观测时点平台未观察到辅导介入（unassisted），
 * 不表示已证明学生独立完成。
 */
public record BktObservation(
        String evidenceId,
        String studentId,
        String knowledgePointId,
        boolean correct,
        boolean hinted,
        Instant occurredAt) {

    public BktObservation {
        Objects.requireNonNull(evidenceId, "evidenceId");
        Objects.requireNonNull(studentId, "studentId");
        Objects.requireNonNull(knowledgePointId, "knowledgePointId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
