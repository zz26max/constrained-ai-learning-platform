package com.learningplatform.modules.learner.evidence;

import com.learningplatform.modules.learner.bkt.BktObservation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 证据时序语义：outcome、U/H、去重、as-of。 */
class EvidenceAdapterTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private EvidenceRecord rec(String id, String outcome, String ind, int hint, boolean current,
                               int revision, long offset) {
        return new EvidenceRecord(id, "s1", "o1", "kp1", "a1", revision, outcome, ind, "test",
                hint, "resolved", current, T0.plusSeconds(offset), T0.plusSeconds(offset),
                T0.plusSeconds(offset));
    }

    private AssistanceEvent delivered(long offset) {
        return new AssistanceEvent("x1", AssistanceEvent.TEACHER_REPLY, "s1", "a1", 1, T0.plusSeconds(offset));
    }

    @Test
    void notApplicableIsNotWrong() {
        var out = EvidenceAdapter.adapt(List.of(rec("e1", "not_applicable", "unassisted", 0, true, 1, 0)));
        assertTrue(out.observations().isEmpty());
        assertEquals("OUTCOME_NOT_GRADED", out.excluded().get(0).reason());
    }

    @Test
    void hintedRequiresDeliveredAssistance() {
        var none = EvidenceAdapter.adapt(List.of(rec("e1", "wrong", "hinted", 2, true, 1, 10)));
        assertEquals(0, none.observations().size());
        assertEquals("ASSISTANCE_TIMING_UNVERIFIED", none.excluded().get(0).reason());

        var before = EvidenceAdapter.adapt(List.of(rec("e1", "wrong", "hinted", 2, true, 1, 10)),
                List.of(delivered(5)));
        assertEquals(1, before.observations().size());
        assertTrue(before.observations().get(0).hinted());

        var after = EvidenceAdapter.adapt(List.of(rec("e1", "wrong", "hinted", 2, true, 1, 10)),
                List.of(delivered(99)));
        assertEquals(0, after.observations().size());
    }

    @Test
    void unassistedContradictedByEarlierDelivery() {
        var out = EvidenceAdapter.adapt(List.of(rec("e1", "correct", "unassisted", 0, true, 1, 10)),
                List.of(delivered(5)));
        assertEquals("INDEPENDENCE_CONTRADICTED", out.excluded().get(0).reason());

        var ok = EvidenceAdapter.adapt(List.of(rec("e1", "correct", "unassisted", 0, true, 1, 10)),
                List.of(delivered(99)));
        assertEquals(1, ok.observations().size());
        assertFalse(ok.observations().get(0).hinted());
    }

    @Test
    void assistedAndUnknownExcluded() {
        var out = EvidenceAdapter.adapt(List.of(
                rec("e1", "correct", "assisted", 3, true, 1, 0),
                rec("e2", "correct", "unknown", 0, true, 2, 10)));
        assertEquals(0, out.observations().size());
        assertTrue(out.excluded().stream().anyMatch(x -> x.reason().equals("ASSISTED_NOT_MODELED")));
        assertTrue(out.excluded().stream().anyMatch(x -> x.reason().equals("INDEPENDENCE_UNKNOWN")));
    }

    @Test
    void duplicateRevisionConsumedOnceAndSupersededExcluded() {
        var out = EvidenceAdapter.adapt(List.of(
                rec("e1", "correct", "unassisted", 0, true, 5, 0),
                rec("e2", "wrong", "unassisted", 0, true, 5, 10),
                rec("e3", "correct", "unassisted", 0, false, 4, 20)));
        assertEquals(1, out.observations().size());
        assertTrue(out.excluded().stream().anyMatch(x -> x.reason().equals("DUPLICATE_REVISION")));
        assertTrue(out.excluded().stream().anyMatch(x -> x.reason().equals("SUPERSEDED")));
    }

    @Test
    void asOfHidesLateEvidence() {
        var records = List.of(
                rec("e1", "correct", "unassisted", 0, true, 1, 0),
                rec("e2", "wrong", "unassisted", 0, true, 2, 100));
        assertEquals(2, EvidenceAdapter.adapt(records).observations().size());
        var asOf = EvidenceAdapter.adapt(records, List.of(), T0.plusSeconds(50));
        assertEquals(1, asOf.observations().size());
        assertEquals("NOT_YET_AVAILABLE_AT_AS_OF", asOf.excluded().get(0).reason());
    }

    @Test
    void availabilityIncludesExactResolutionBoundaryButOrderingUsesAttemptTime() {
        var earlierAttempt = new EvidenceRecord("early", "s1", "o1", "kp1", "a1", 1,
                "correct", "unassisted", "test", 0, "resolved", true,
                T0.plusSeconds(10), T0.plusSeconds(70), T0.plusSeconds(100));
        var laterAttempt = rec("later", "wrong", "unassisted", 0, true, 2, 30);
        var records = List.of(laterAttempt, earlierAttempt);
        var justBefore = EvidenceAdapter.adapt(records, List.of(), T0.plusSeconds(100).minusNanos(1));
        assertEquals(List.of("later"), justBefore.observations().stream().map(BktObservation::evidenceId).toList());
        assertEquals("early", justBefore.excluded().getFirst().evidenceId());
        assertEquals("NOT_YET_AVAILABLE_AT_AS_OF", justBefore.excluded().getFirst().reason());

        var exact = EvidenceAdapter.adapt(records, List.of(), T0.plusSeconds(100));
        assertEquals(List.of("early", "later"), exact.observations().stream().map(BktObservation::evidenceId).toList());
        assertTrue(exact.excluded().isEmpty());
        assertEquals(T0.plusSeconds(100), earlierAttempt.availableAt());
    }

    @Test
    void deterministicOrdering() {
        var input = List.of(
                rec("e3", "correct", "unassisted", 0, true, 3, 20),
                rec("e1", "wrong", "unassisted", 0, true, 1, 0),
                rec("e2", "correct", "unassisted", 0, true, 2, 10));
        var a = EvidenceAdapter.adapt(input);
        var b = EvidenceAdapter.adapt(input);
        assertEquals(List.of("e1", "e2", "e3"), a.observations().stream().map(BktObservation::evidenceId).toList());
        assertEquals(a.observations(), b.observations());
    }
}
