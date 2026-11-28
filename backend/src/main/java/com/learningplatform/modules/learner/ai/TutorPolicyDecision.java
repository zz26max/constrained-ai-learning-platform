package com.learningplatform.modules.learner.ai;

import java.util.List;
import java.util.HashSet;

/**
 * 辅导策略决策结果（服务端强制，不依赖 Prompt 约束）。
 *
 * @param scenario 服务端确认的实际场景
 * @param allowCodeBlocks 是否允许输出代码块
 * @param allowCompleteSolution 是否允许完整解答
 * @param maxHintLevel 允许的最高提示级别
 * @param refusalReason 拒绝原因（为空表示允许）
 */
public record TutorPolicyDecision(
        AiScenario scenario,
        boolean allowCodeBlocks,
        boolean allowCompleteSolution,
        int maxHintLevel,
        List<String> allowedModes,
        String refusalReason) {

    static final List<String> RESTRICTED_MODES = List.of("concept", "debug_hint", "guided_question");

    public TutorPolicyDecision {
        allowedModes = allowedModes == null ? List.of() : List.copyOf(allowedModes);
    }

    public boolean allowed() {
        return refusalReason == null;
    }

    /** 只有本轮已接线的受限作业场景可执行；其他能力须经独立授权与实现。 */
    public boolean supportsAssignmentTutoring() {
        return allowed() && scenario == AiScenario.ASSIGNMENT_TUTORING
                && !allowCodeBlocks && !allowCompleteSolution && maxHintLevel >= 1 && maxHintLevel <= 3
                && !allowedModes.isEmpty() && RESTRICTED_MODES.containsAll(allowedModes)
                && new HashSet<>(allowedModes).size() == allowedModes.size();
    }

    public boolean allowsHintLevel(int level) {
        return supportsAssignmentTutoring() && level >= 1 && level <= maxHintLevel;
    }

    public boolean allowsMode(String mode) {
        return supportsAssignmentTutoring() && mode != null && allowedModes.contains(mode);
    }

    /** 评价进行中一律禁止完整解答与代码块。 */
    public static TutorPolicyDecision restrictForAssessment(AiScenario scenario, int maxHintLevel) {
        return new TutorPolicyDecision(scenario, false, false, maxHintLevel,
                RESTRICTED_MODES, null);
    }

    public static TutorPolicyDecision refused(AiScenario scenario, String reason) {
        return new TutorPolicyDecision(scenario, false, false, 0, List.of(), reason);
    }
}
