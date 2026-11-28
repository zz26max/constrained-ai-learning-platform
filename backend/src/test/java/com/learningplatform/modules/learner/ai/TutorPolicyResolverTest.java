package com.learningplatform.modules.learner.ai;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 统一策略解析：复用既有策略字段，输出服务端强制决策。 */
class TutorPolicyResolverTest {

    private final TutorPolicyResolver resolver = new TutorPolicyResolver();

    private Map<String, Object> policy(int maxHintLevel, boolean restrict, boolean allowCode) {
        Map<String, Object> map = new HashMap<>();
        map.put("enabled", true);
        map.put("allowedActions", List.of("ask", "concept", "next_hint"));
        map.put("requireAttemptFromLevel", 2);
        map.put("dailyAssignmentLimit", 12);
        map.put("maxOutputTokens", 800);
        map.put("maxHintLevel", maxHintLevel);
        map.put("restrictCompleteSolution", restrict);
        map.put("allowCodeBlocks", allowCode);
        map.put("allowedModes", List.of("concept", "debug_hint", "guided_question"));
        return map;
    }

    @Test
    void assessmentScenarioForbidsCodeBlocksAndCompleteSolution() {
        TutorPolicyDecision decision = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, policy(2, true, false));
        assertThat(decision.allowed()).isTrue();
        assertThat(decision.supportsAssignmentTutoring()).isTrue();
        assertThat(decision.allowCodeBlocks()).isFalse();
        assertThat(decision.allowCompleteSolution()).isFalse();
        assertThat(decision.maxHintLevel()).isEqualTo(2);
    }

    @Test
    void inconsistentRestrictedPolicyIsRefused() {
        TutorPolicyDecision decision = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, policy(3, false, true));
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.allowCodeBlocks()).isFalse();
        assertThat(decision.allowCompleteSolution()).isFalse();
        assertThat(decision.maxHintLevel()).isZero();
    }

    @Test
    void allNotYetEnabledScenariosAreRefused() {
        for (AiScenario scenario : AiScenario.values()) {
            if (scenario == AiScenario.ASSIGNMENT_TUTORING) continue;
            TutorPolicyDecision decision = resolver.resolve(scenario, policy(3, true, false));
            assertThat(decision.allowed()).isFalse();
            assertThat(decision.supportsAssignmentTutoring()).isFalse();
        }
    }

    @Test
    void maxHintLevelComesFromTeacherPolicy() {
        var low = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, policy(1, true, false));
        var high = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, policy(3, true, false));
        assertThat(low.maxHintLevel()).isEqualTo(1);
        assertThat(low.allowsHintLevel(1)).isTrue();
        assertThat(low.allowsHintLevel(2)).isFalse();
        assertThat(high.allowsHintLevel(3)).isTrue();
        assertThat(high.allowsHintLevel(4)).isFalse();
    }

    @Test
    void missingPolicyIsRefusedNotSilentlyAllowed() {
        TutorPolicyDecision decision = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, null);
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.refusalReason()).isEqualTo("POLICY_UNAVAILABLE");
        assertThat(decision.maxHintLevel()).isZero();
    }

    @Test
    void missingScenarioIsRefused() {
        TutorPolicyDecision decision = resolver.resolve(null, policy(2, true, false));
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.refusalReason()).isEqualTo("SCENARIO_UNRESOLVED");
    }

    @Test
    void missingRequiredFieldsDoNotAuthorizeGeneration() {
        var incomplete = policy(2, true, false);
        incomplete.remove("allowedModes");
        TutorPolicyDecision decision = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, incomplete);
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.maxHintLevel()).isZero();
        assertThat(decision.allowCodeBlocks()).isFalse();
        assertThat(decision.allowCompleteSolution()).isFalse();
        assertThat(decision.allowedModes()).isEmpty();
    }

    @Test
    void disabledPolicyDoesNotAuthorizeGeneration() {
        var disabled = policy(3, true, false);
        disabled.put("enabled", false);
        assertThat(resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, disabled).allowed()).isFalse();
    }

    @Test
    void allowedModesAreAnImmutableValidatedSubset() {
        var configured = policy(2, true, false);
        configured.put("allowedModes", new java.util.ArrayList<>(List.of("concept")));
        var decision = resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, configured);
        assertThat(decision.allowsMode("concept")).isTrue();
        assertThat(decision.allowsMode("debug_hint")).isFalse();
        assertThat(decision.allowsMode(null)).isFalse();
        configured.put("allowedModes", List.of());
        assertThat(decision.allowedModes()).containsExactly("concept");
        assertThat(resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, configured).allowed()).isFalse();
    }

    @Test
    void invalidRequiredBoundsAreRefused() {
        for (String field : List.of("maxHintLevel", "maxOutputTokens", "requireAttemptFromLevel", "dailyAssignmentLimit")) {
            var malformed = policy(2, true, false);
            malformed.put(field, 0);
            assertThat(resolver.resolve(AiScenario.ASSIGNMENT_TUTORING, malformed).supportsAssignmentTutoring()).isFalse();
        }
    }
}
