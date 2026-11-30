package com.learningplatform.modules.learner.evidence;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 作答时间语义与辅导版本关联。 */
class EvidenceTimingPolicyTest {

    private static final Instant T0 = Instant.parse("2026-05-01T00:00:00Z");

    private EvidenceRecord ev(String ind, int hint, int revision, Instant attemptAt) {
        return new EvidenceRecord("e1", "s1", "o1", "kp1", "a1", revision, "wrong", ind, "test",
                hint, "resolved", true, attemptAt, attemptAt.plusSeconds(60), attemptAt.plusSeconds(60));
    }

    private AssistanceEvent assist(Integer revision, Instant deliveredAt) {
        return new AssistanceEvent("x1", AssistanceEvent.TEACHER_REPLY, "s1", "a1", revision, deliveredAt);
    }

    @Test
    void assistanceComparedWithAttemptNotEvidenceWriteTime() {
        // 交付晚于作答但早于证据写入（+60s）→ 不得判为 H
        var e = ev("hinted", 2, 1, T0);
        var late = assist(1, T0.plusSeconds(30));
        assertEquals("ASSISTANCE_TIMING_UNVERIFIED",
                EvidenceTimingPolicy.classify(e, List.of(late)).reason());

        var early = assist(1, T0.minusSeconds(10));
        assertEquals(EvidenceTimingPolicy.Verdict.H, EvidenceTimingPolicy.classify(e, List.of(early)).verdict());
    }

    @Test
    void exactAttemptBoundaryRequiresSameRevisionAndNoFutureDelivery() {
        var e = ev("hinted", 2, 1, T0);
        assertEquals(EvidenceTimingPolicy.Verdict.H,
                EvidenceTimingPolicy.classify(e, List.of(assist(1, T0))).verdict());
        assertEquals("ASSISTANCE_UNCONFIRMED_VERSION",
                EvidenceTimingPolicy.classify(e, List.of(assist(2, T0))).reason());
        assertEquals("ASSISTANCE_TIMING_UNVERIFIED",
                EvidenceTimingPolicy.classify(e, List.of(assist(1, T0.plusNanos(1)))).reason());
    }

    @Test
    void assistanceFromOtherRevisionIsUnconfirmed() {
        var e = ev("hinted", 2, 2, T0);
        var otherRev = assist(1, T0.minusSeconds(10));
        // 已交付但版本不一致 -> 既不能判 H，也不能当无介入
        assertEquals("ASSISTANCE_UNCONFIRMED_VERSION",
                EvidenceTimingPolicy.classify(e, List.of(otherRev)).reason());
        assertFalse(EvidenceTimingPolicy.hasAssistanceBefore(e, List.of(otherRev)));
    }

    @Test
    void assistanceWithoutRevisionIsUnconfirmed() {
        var e = ev("hinted", 2, 1, T0);
        var noRev = assist(null, T0.minusSeconds(10));
        assertEquals("ASSISTANCE_UNCONFIRMED_VERSION",
                EvidenceTimingPolicy.classify(e, List.of(noRev)).reason());
    }

    @Test
    void unknownAttemptTimeExcluded() {
        var e = new EvidenceRecord("e1", "s1", "o1", "kp1", "a1", 1, "correct", "unassisted", "t",
                0, "resolved", true, null, T0, T0);
        assertEquals("ATTEMPT_TIME_UNKNOWN",
                EvidenceTimingPolicy.classify(e, List.of()).reason());
    }

    @Test
    void unassistedWithEarlierSameRevisionAssistanceContradicted() {
        var e = ev("unassisted", 0, 1, T0);
        assertTrue(EvidenceTimingPolicy.hasAssistanceBefore(e, List.of(assist(1, T0.minusSeconds(5)))));
        assertEquals("INDEPENDENCE_CONTRADICTED",
                EvidenceTimingPolicy.classify(e, List.of(assist(1, T0.minusSeconds(5)))).reason());
        // 版本不一致的已交付辅导 -> 保守排除，不得归为 U
        assertEquals("ASSISTANCE_UNCONFIRMED_VERSION",
                EvidenceTimingPolicy.classify(e, List.of(assist(9, T0.minusSeconds(5)))).reason());
    }
}
