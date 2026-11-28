package com.learningplatform.modules.learner.v3;

import com.learningplatform.modules.learner.bkt.BktModelProfiles;


import com.learningplatform.modules.learner.evidence.EvidenceRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** knowledge-v3 影子计算与学习者上下文：开关、状态、隔离。 */
class KnowledgeV3ShadowTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private List<EvidenceRecord> evidence(int n) {
        return java.util.stream.IntStream.range(0, n)
                .mapToObj(i -> new EvidenceRecord("e" + i, "s1", "o1", "kp1", "a1", i + 1,
                        i % 2 == 0 ? "correct" : "wrong", "unassisted", "test", 0, "resolved", true,
                        T0.plusSeconds(i), T0.plusSeconds(i), T0.plusSeconds(i)))
                .toList();
    }

    @Test
    void disabledByDefault() {
        var svc = new KnowledgeV3Service(false);
        var r = svc.compute("s1", "kp1", evidence(5), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.DISABLED, r.status());
        assertTrue(Double.isNaN(r.posterior()));
    }

    @Test
    void availableWithEnoughEvidence() {
        var svc = new KnowledgeV3Service(true);
        var r = svc.compute("s1", "kp1", evidence(6), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.AVAILABLE_EXPERIMENTAL, r.status());
        assertTrue(r.posterior() > 0 && r.posterior() < 1);
        assertTrue(r.nextPrior() >= r.posterior(), "学习转移应使下一次先验不低于后验");
        assertEquals("synthetic", r.dataSource());
    }

    @Test
    void insufficientAndUnsupported() {
        var svc = new KnowledgeV3Service(true);
        assertEquals(KnowledgeV3Status.INSUFFICIENT_EVIDENCE,
                svc.compute("s1", "kp1", List.of(), BktModelProfiles.BKT6).status());
        var assisted = List.of(new EvidenceRecord("e1", "s1", "o1", "kp1", "a1", 1, "correct",
                "assisted", "test", 3, "resolved", true, T0, T0, T0));
        assertEquals(KnowledgeV3Status.UNSUPPORTED_EVIDENCE,
                svc.compute("s1", "kp1", assisted, BktModelProfiles.BKT6).status());
    }

    @Test
    void insufficientEvidenceCarriesNoProbability() {
        var svc = new KnowledgeV3Service(true);
        // 只有 1 条有效观测：状态 INSUFFICIENT_EVIDENCE，且不得携带可消费概率
        var one = svc.compute("s1", "kp1", evidence(1), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.INSUFFICIENT_EVIDENCE, one.status());
        assertTrue(Double.isNaN(one.posterior()), "INSUFFICIENT 状态下 posterior 必须不可用");
        assertTrue(Double.isNaN(one.nextPrior()), "INSUFFICIENT 状态下 nextPrior 必须不可用");

        var two = svc.compute("s1", "kp1", evidence(2), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.INSUFFICIENT_EVIDENCE, two.status());
        assertTrue(Double.isNaN(two.posterior()));
        assertTrue(Double.isNaN(two.nextPrior()));

        // 达到门槛才可输出
        var six = svc.compute("s1", "kp1", evidence(6), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.AVAILABLE_EXPERIMENTAL, six.status());
        assertFalse(Double.isNaN(six.posterior()));
    }
    @Test
    void historicalAsOfDegradesSafely() {
        var svc = new KnowledgeV3Service(true);
        var evidence = evidence(6);
        // 观测充足，但请求历史截面：系统无证据版本历史 -> 必须安全降级
        var historical = svc.computeWithAssistance("s1", "kp1", evidence, List.of(),
                java.time.Instant.parse("2026-01-01T00:00:03Z"), BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.UNSUPPORTED_EVIDENCE, historical.status());
        assertTrue(Double.isNaN(historical.posterior()));
        assertTrue(Double.isNaN(historical.nextPrior()));
        assertTrue(historical.unavailableReason().contains("历史截面不可恢复"));
        // 同一批证据在不请求历史时仍可计算
        var current = svc.computeWithAssistance("s1", "kp1", evidence, List.of(), null, BktModelProfiles.BKT6);
        assertEquals(KnowledgeV3Status.AVAILABLE_EXPERIMENTAL, current.status());
    }
    @Test
    void deterministic() {
        var svc = new KnowledgeV3Service(true);
        var a = svc.compute("s1", "kp1", evidence(6), BktModelProfiles.BKT6);
        var b = svc.compute("s1", "kp1", evidence(6), BktModelProfiles.BKT6);
        assertEquals(a, b);
    }

}
