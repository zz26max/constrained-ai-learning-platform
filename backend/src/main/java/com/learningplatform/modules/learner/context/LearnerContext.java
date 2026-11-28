package com.learningplatform.modules.learner.context;

import java.time.Instant;
import java.util.List;

/**
 * 提供给 AI 助教的学习者上下文（最小化、可追溯）。
 *
 * <p>禁止把学生全量历史、所有会话或整个题库塞进来。字段只在场景需要时填充。
 */
public record LearnerContext(
        String studentId,
        String knowledgePointId,
        String ruleState,
        String evidenceSummary,
        int validEvidenceCount,
        int excludedEvidenceCount,
        Instant lastEvidenceAt,
        String experimentalModelStatus,
        String experimentalModelNote,
        List<String> suggestedSupportModes) {

    /** 无数据时的显式状态，禁止返回编造的学习诊断。 */
    public static LearnerContext unavailable(String studentId, String knowledgePointId, String reason) {
        return new LearnerContext(studentId, knowledgePointId, "unknown", reason,
                0, 0, null, "DISABLED", reason, List.of("general_support"));
    }
}
