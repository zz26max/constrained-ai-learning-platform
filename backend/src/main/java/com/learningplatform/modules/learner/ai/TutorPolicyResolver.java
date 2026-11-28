package com.learningplatform.modules.learner.ai;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 将已有作业政策解析成统一执行约束。
 * <p>本阶段只启用受限作业辅导。缺失、无效或尚未开放的场景/政策不产生可执行决定。
 * 请求的具体层级由调用方通过决定的 {@link TutorPolicyDecision#allowsHintLevel(int)}
 * 检查，以保留同步超限与异步受控降级的既有语义。
 */
@Component
public class TutorPolicyResolver {

    public TutorPolicyDecision resolve(AiScenario scenario, Map<String, Object> policy) {
        if (scenario == null) {
            return TutorPolicyDecision.refused(null, "SCENARIO_UNRESOLVED");
        }
        if (scenario != AiScenario.ASSIGNMENT_TUTORING) {
            return TutorPolicyDecision.refused(scenario, "SCENARIO_NOT_ENABLED");
        }
        if (policy == null) {
            return TutorPolicyDecision.refused(scenario, "POLICY_UNAVAILABLE");
        }
        if (!Boolean.TRUE.equals(policy.get("enabled"))) {
            return TutorPolicyDecision.refused(scenario, "POLICY_DISABLED");
        }
        Integer maxHintLevel = boundedInteger(policy.get("maxHintLevel"), 1, 3);
        List<String> modes = values(policy.get("allowedModes"), TutorPolicyDecision.RESTRICTED_MODES);
        if (maxHintLevel == null || modes.isEmpty()
                || !Boolean.TRUE.equals(policy.get("restrictCompleteSolution"))
                || !Boolean.FALSE.equals(policy.get("allowCodeBlocks"))
                || values(policy.get("allowedActions"), List.of("ask", "concept", "next_hint")).isEmpty()
                || boundedInteger(policy.get("requireAttemptFromLevel"), 1, 2) == null
                || boundedInteger(policy.get("dailyAssignmentLimit"), 1, 12) == null
                || boundedInteger(policy.get("maxOutputTokens"), 1, 800) == null) {
            return TutorPolicyDecision.refused(scenario, "POLICY_INVALID");
        }
        return new TutorPolicyDecision(scenario, false, false, maxHintLevel, modes, null);
    }

    private static Integer boundedInteger(Object value, int min, int max) {
        if (!(value instanceof Number number)) return null;
        int level = number.intValue();
        return number.doubleValue() == level && level >= min && level <= max ? level : null;
    }

    private static List<String> values(Object value, List<String> allowed) {
        if (!(value instanceof List<?> list) || list.isEmpty()) return List.of();
        List<String> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof String mode) || !allowed.contains(mode)) {
                return List.of();
            }
            result.add(mode);
        }
        return new HashSet<>(result).size() == result.size() ? List.copyOf(result) : List.of();
    }
}
