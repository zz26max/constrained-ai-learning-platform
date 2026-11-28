package com.learningplatform.modules.learner.ai;

/**
 * 只发送教学方式建议，而非学生状态、成绩或证据。当前仅适用于受限作业辅导。
 */
public enum LearnerGuidance {
    GENERAL_SUPPORT,
    FOUNDATION_REVIEW,
    GUIDED_PRACTICE,
    CONCISE_REVIEW;

    public static LearnerGuidance from(AiContext context) {
        if (context == null || !context.accessible() || context.scenario() != AiScenario.ASSIGNMENT_TUTORING
                || context.learnerRules().isEmpty()) return GENERAL_SUPPORT;
        if (context.learnerRules().stream().anyMatch(rule -> "needs_practice".equals(rule.ruleState()))) {
            return FOUNDATION_REVIEW;
        }
        if (context.learnerRules().stream().anyMatch(rule ->
                !"learning".equals(rule.ruleState()) && !"basically_mastered".equals(rule.ruleState()))) {
            return GENERAL_SUPPORT;
        }
        if (context.learnerRules().stream().anyMatch(rule -> "learning".equals(rule.ruleState()))) {
            return GUIDED_PRACTICE;
        }
        return CONCISE_REVIEW;
    }
}
