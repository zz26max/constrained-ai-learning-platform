package com.learningplatform.modules.learner.evidence;

import java.time.Instant;

/**
 * 学习证据的时序与独立性语义（纯函数）。
 *
 * <h2>时间基准</h2>
 * 判断"辅导是否先于作答"一律使用 {@link EvidenceRecord#attemptAt()}（提交/快照时刻），
 * <b>不得</b>使用证据写入时间 {@code occurredAt}。
 *
 * <h2>版本关联</h2>
 * 辅导事件若带工作区版本，必须与该证据的版本一致，否则视为不相关；
 * 缺失版本时按保守策略<b>不作为</b>该次作答的介入证据。
 */
public final class EvidenceTimingPolicy {

    private EvidenceTimingPolicy() {}

    public enum Verdict { U, H, EXCLUDE }

    public record Decision(Verdict verdict, String reason) {}

    public static Decision classify(EvidenceRecord e, Iterable<AssistanceEvent> events) {
        if (!e.graded()) {
            return new Decision(Verdict.EXCLUDE, "OUTCOME_NOT_GRADED");
        }
        if (e.attemptAt() == null) {
            return new Decision(Verdict.EXCLUDE, "ATTEMPT_TIME_UNKNOWN");
        }
        String ind = e.independence() == null ? "unknown" : e.independence();
        return switch (ind) {
            case "assisted" -> new Decision(Verdict.EXCLUDE, "ASSISTED_NOT_MODELED");
            case "unknown" -> new Decision(Verdict.EXCLUDE, "INDEPENDENCE_UNKNOWN");
            case "hinted" -> {
                if (e.hintLevel() < 1) {
                    yield new Decision(Verdict.EXCLUDE, "HINT_LEVEL_INCONSISTENT");
                }
                if (hasAssistanceBefore(e, events)) {
                    yield new Decision(Verdict.H, null);
                }
                yield hasUnconfirmedAssistanceBefore(e, events)
                        ? new Decision(Verdict.EXCLUDE, "ASSISTANCE_UNCONFIRMED_VERSION")
                        : new Decision(Verdict.EXCLUDE, "ASSISTANCE_TIMING_UNVERIFIED");
            }
            case "unassisted" -> {
                if (e.hintLevel() != 0) {
                    yield new Decision(Verdict.EXCLUDE, "UNASSISTED_WITH_HINT_LEVEL");
                }
                if (hasAssistanceBefore(e, events)) {
                    yield new Decision(Verdict.EXCLUDE, "INDEPENDENCE_CONTRADICTED");
                }
                if (hasUnconfirmedAssistanceBefore(e, events)) {
                    yield new Decision(Verdict.EXCLUDE, "ASSISTANCE_UNCONFIRMED_VERSION");
                }
                yield new Decision(Verdict.U, null);
            }
            default -> new Decision(Verdict.EXCLUDE, "INDEPENDENCE_UNRECOGNIZED");
        };
    }

    /** 同学生、同作业、同工作区版本，且交付时间不晚于作答时间。 */
    public static boolean hasAssistanceBefore(EvidenceRecord e, Iterable<AssistanceEvent> events) {
        if (events == null) {
            return false;
        }
        for (AssistanceEvent a : events) {
            if (!e.studentId().equals(a.studentId()) || !e.assignmentId().equals(a.assignmentId())) {
                continue;
            }
            if (!sameRevision(e, a)) {
                continue;
            }
            if (a.deliveredAt() == null || a.deliveredAt().isAfter(e.attemptAt())) {
                continue;
            }
            return true;
        }
        return false;
    }

    /** 已交付但不早于作答、或版本无法确认的辅导，禁止直接归为 U 或 H。 */
    public static boolean hasUnconfirmedAssistanceBefore(EvidenceRecord e, Iterable<AssistanceEvent> events) {
        if (events == null || e.attemptAt() == null) {
            return false;
        }
        for (AssistanceEvent a : events) {
            if (!e.studentId().equals(a.studentId()) || !e.assignmentId().equals(a.assignmentId())) {
                continue;
            }
            if (a.deliveredAt() == null || a.deliveredAt().isAfter(e.attemptAt())) {
                continue;
            }
            if (!sameRevision(e, a)) {
                return true;
            }
        }
        return false;
    }

    /** 版本必须可证明一致；事件缺版本时按保守策略视为不相关。 */
    public static boolean sameRevision(EvidenceRecord e, AssistanceEvent a) {
        return a.workspaceRevision() != null && a.workspaceRevision() == e.workspaceRevision();
    }

    public static boolean availableAsOf(EvidenceRecord e, Instant asOf) {
        return asOf == null || !e.availableAt().isAfter(asOf);
    }
}