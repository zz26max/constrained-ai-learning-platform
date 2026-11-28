package com.learningplatform.modules.learner.evidence;

import com.learningplatform.modules.learner.bkt.BktObservation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 answer_evidence 适配为 BKT 观测（确定性、只读、带排除原因）。
 *
 * <p>排序依据 {@code attemptAt}（可信作答时间），不是证据写入时间。
 * 可获得时间仅用于 as-of 过滤。
 */
public final class EvidenceAdapter {

    private EvidenceAdapter() {}

    public record Excluded(String evidenceId, String reason, Instant attemptAt) {}

    public record Adapted(List<BktObservation> observations, List<Excluded> excluded) {}

    public static Adapted adapt(List<EvidenceRecord> records) {
        return adapt(records, List.of(), null);
    }

    public static Adapted adapt(List<EvidenceRecord> records, List<AssistanceEvent> events) {
        return adapt(records, events, null);
    }

    public static Adapted adapt(List<EvidenceRecord> records, List<AssistanceEvent> events, Instant asOf) {
        List<EvidenceRecord> sorted = new ArrayList<>(records == null ? List.of() : records);
        sorted.sort(Comparator
                .comparing((EvidenceRecord r) -> r.attemptAt() == null ? Instant.MAX : r.attemptAt())
                .thenComparing(EvidenceRecord::evidenceId));

        Map<String, List<AssistanceEvent>> byAssignment = new LinkedHashMap<>();
        if (events != null) {
            for (AssistanceEvent a : events) {
                byAssignment.computeIfAbsent(a.studentId() + "#" + a.assignmentId(),
                        k -> new ArrayList<>()).add(a);
            }
        }

        List<BktObservation> kept = new ArrayList<>();
        List<Excluded> excluded = new ArrayList<>();
        Set<String> consumed = new LinkedHashSet<>();

        for (EvidenceRecord r : sorted) {
            if (!EvidenceTimingPolicy.availableAsOf(r, asOf)) {
                excluded.add(new Excluded(r.evidenceId(), "NOT_YET_AVAILABLE_AT_AS_OF", r.attemptAt()));
                continue;
            }
            String structural = structuralReject(r);
            if (structural != null) {
                excluded.add(new Excluded(r.evidenceId(), structural, r.attemptAt()));
                continue;
            }
            List<AssistanceEvent> assists = byAssignment.getOrDefault(
                    r.studentId() + "#" + r.assignmentId(), List.of());
            EvidenceTimingPolicy.Decision d = EvidenceTimingPolicy.classify(r, assists);
            if (d.verdict() == EvidenceTimingPolicy.Verdict.EXCLUDE) {
                excluded.add(new Excluded(r.evidenceId(), d.reason(), r.attemptAt()));
                continue;
            }
            String revisionKey = r.assignmentId() + "#" + r.workspaceRevision() + "#" + r.knowledgePointId();
            if (!consumed.add(revisionKey)) {
                excluded.add(new Excluded(r.evidenceId(), "DUPLICATE_REVISION", r.attemptAt()));
                continue;
            }
            kept.add(new BktObservation(r.evidenceId(), r.studentId(), r.knowledgePointId(),
                    r.correct(), d.verdict() == EvidenceTimingPolicy.Verdict.H, r.attemptAt()));
        }
        return new Adapted(List.copyOf(kept), List.copyOf(excluded));
    }

    private static String structuralReject(EvidenceRecord r) {
        if (r.studentId() == null || r.knowledgePointId() == null || r.assignmentId() == null) {
            return "MISSING_KEY";
        }
        if (!r.currentSlot()) {
            return "SUPERSEDED";
        }
        if (r.evidenceQuality() != null
                && (r.evidenceQuality().contains("quarantine") || r.evidenceQuality().contains("pending")
                    || r.evidenceQuality().contains("invalid"))) {
            return "EVIDENCE_QUALITY";
        }
        return null;
    }
}