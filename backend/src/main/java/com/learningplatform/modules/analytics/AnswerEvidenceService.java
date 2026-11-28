package com.learningplatform.modules.analytics;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.learningplatform.modules.analytics.AnswerEvidenceStore.CheckRow;
import com.learningplatform.modules.analytics.AnswerEvidenceStore.NewEvidence;
import com.learningplatform.modules.analytics.AnswerEvidenceStore.Snapshot;
import com.learningplatform.modules.analytics.AnswerEvidenceStore.SubmissionRow;

/**
 * 自动判题证据的生产与对账。
 *
 * <p>三条不变量：</p>
 * <ol>
 *   <li><b>快速失败于主链路之外</b>：本类的任何异常都不得让判题本身失败</li>
 *   <li><b>current 由版本排序决定</b>，不由完成顺序决定</li>
 *   <li><b>对账只补推导字段，不改判定事实</b>（7 列白名单）</li>
 * </ol>
 */
@Service
public class AnswerEvidenceService {

    private static final Logger LOG = LoggerFactory.getLogger(AnswerEvidenceService.class);

    /** 独立性四值。 */
    public static final String UNASSISTED = "unassisted";
    public static final String HINTED = "hinted";
    public static final String ASSISTED = "assisted";
    public static final String UNKNOWN = "unknown";

    /** 依据代码（9 值）。 */
    public static final String BASIS_HELP = "help_reply_before_submit";
    public static final String BASIS_HINT = "tutoring_hint_before_submit";
    public static final String BASIS_NO_HINT = "no_hint_policy_enabled_at_submit";
    public static final String BASIS_POLICY_DISABLED = "policy_disabled_at_submit";
    public static final String BASIS_POLICY_UNAVAILABLE = "policy_unavailable";
    public static final String BASIS_PENDING = "no_submission_pending";
    public static final String BASIS_WINDOW_EXPIRED = "no_submission_after_window";
    public static final String BASIS_ERROR = "derivation_error";
    public static final String BASIS_MEASUREMENT = "measurement_mode_tutoring_disabled";

    /** 证据质量（10 值）。 */
    public static final String Q_VALID_UNASSISTED = "valid_unassisted";
    public static final String Q_HINTED_CORRECT = "hinted_correct";
    public static final String Q_HINTED_WRONG = "hinted_wrong";
    public static final String Q_ASSISTED_CORRECT = "assisted_correct";
    public static final String Q_ASSISTED_WRONG = "assisted_wrong";
    public static final String Q_UNKNOWN = "unknown_independence";
    public static final String Q_INVALID_EXECUTION = "invalid_execution";

    private final AnswerEvidenceStore store;
    private final com.learningplatform.modules.analytics.service.LearningEventService events;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final boolean enabled;
    private final int pendingDays;
    private final int maxAttempts;

    public AnswerEvidenceService(AnswerEvidenceStore store,
                                 com.learningplatform.modules.analytics.service.LearningEventService events,
                                 Clock clock, PlatformTransactionManager manager,
                                 @Value("${analytics.check-evidence-enabled:false}") boolean enabled,
                                 @Value("${analytics.independence-pending-days:30}") int pendingDays,
                                 @Value("${analytics.evidence-max-attempts:8}") int maxAttempts) {
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.pendingDays = pendingDays;
        this.maxAttempts = maxAttempts;
        this.enabled = enabled;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public boolean enabled() {
        return enabled;
    }

    // ------------------------------------------------------------------
    // 写入（职责：check completed → answer_evidence）
    // ------------------------------------------------------------------

    /** 幂等入口；失败由调用方记录失败状态，不影响判题。 */
    public void record(String checkId) {
        if (!enabled) {
            return;
        }
        try {
            if (recordOnce(checkId)) {
                store.clearFailure(key("write", checkId));
            }
        } catch (DuplicateKeyException conflict) {
            // 唯一键冲突有两种成因：1) 同一条 check 已写入（真幂等）；2) 不同 check 并发抢占
            // 同一 (student, assignment, kp) 的 current 槽位 —— 此时本行尚未落库，必须重试一次。
            if (store.evidenceExists(checkId)) {
                store.clearFailure(key("write", checkId));
                return;
            }
            try {
                if (recordOnce(checkId)) {
                    store.clearFailure(key("write", checkId));
                }
            } catch (RuntimeException retryFailure) {
                store.recordFailure(key("write", checkId), "write",
                        retryFailure.getClass().getSimpleName(), clock.instant(), maxAttempts);
            }
        } catch (RuntimeException failure) {
            LOG.warn("Evidence write failed checkId={} type={}", checkId, failure.getClass().getSimpleName());
            store.recordFailure(key("write", checkId), "write", failure.getClass().getSimpleName(),
                    clock.instant(), maxAttempts);
        }
    }

    private boolean recordOnce(String checkId) {
        CheckRow check = store.findCheck(checkId).orElse(null);
        if (check == null || !"completed".equals(check.status()) || check.result() == null) {
            return false;
        }
        if (store.evidenceExists(checkId)) {
            return true;
        }
        Snapshot snapshot = store.findSnapshot(checkId).orElse(null);
        if (snapshot == null || snapshot.primaryKnowledgePointId() == null) {
            // 无快照（1a 上线前的判题）或无主知识点：按设计不产证据，不是失败
            return true;
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Independence independence = resolve(snapshot.assignmentId(), snapshot.studentId(), snapshot.revision());
        Outcome outcome = outcomeOf(check);
        String errorClass = errorClassOf(check, snapshot);
        String quality = qualityOf(outcome, independence, errorClass);

        Boolean created = tx.execute(status -> {
            String kp = snapshot.primaryKnowledgePointId();
            var current = store.findCurrent(snapshot.studentId(), snapshot.assignmentId(), kp, true);
            boolean isNewer = current.isEmpty()
                    || newerThan(snapshot.revision(), snapshot.policyVersion(),
                                 current.get().revision(), current.get().policyVersion());
            if (!isNewer) {
                // 旧 revision 后到：只存档，不抢占 current
                store.insertEvidence(newEvidence(UUID.randomUUID().toString(), snapshot, check, independence,
                        outcome, errorClass, quality, false, now));
                return Boolean.TRUE;
            }
            current.ifPresent(row -> store.supersede(row.id(), now));
            store.insertEvidence(newEvidence(UUID.randomUUID().toString(), snapshot, check, independence,
                    outcome, errorClass, quality, true, now));
            return Boolean.TRUE;
        });
        if (events != null) {
            events.checker(snapshot.studentId(), check.offeringId(), snapshot.assignmentId(), "check_completed",
                    "check:" + checkId, now);
        }
        return Boolean.TRUE.equals(created);    }

    private NewEvidence newEvidence(String id, Snapshot snapshot, CheckRow check, Independence independence,
                                    Outcome outcome, String errorClass, String quality, boolean current, Instant now) {
        int total = totalRules(check);
        List<String> failed = failedRuleIds(check);
        return new NewEvidence(id, snapshot.studentId(), check.offeringId(), snapshot.assignmentId(),
                snapshot.primaryKnowledgePointId(), independence.submissionId(), snapshot.checkId(),
                snapshot.revision(), snapshot.policyVersion(), snapshot.checkerVersion(), snapshot.ruleSetHash(),
                total, failed.size(), toJson(failed), outcome.value(), errorClass,
                independence.value(), independence.basis(), independence.resolved(),
                independence.resolved() == 1 ? now : null, independence.hintLevel(), quality, current, now);
    }

    // ------------------------------------------------------------------
    // 对账（职责：临时态 → 确定值）
    // ------------------------------------------------------------------

    public void reconcile(String evidenceId) {
        if (!enabled) {
            return;
        }
        try {
            if (reconcileOnce(evidenceId)) {
                store.clearFailure(key("resolve", evidenceId));
            }
        } catch (RuntimeException failure) {
            LOG.warn("Evidence reconcile failed evidenceId={} type={}", evidenceId, failure.getClass().getSimpleName());
            store.recordFailure(key("resolve", evidenceId), "resolve", failure.getClass().getSimpleName(),
                    clock.instant(), maxAttempts);
        }
    }

    private boolean reconcileOnce(String evidenceId) {
        var pending = store.findPending(evidenceId).orElse(null);
        if (pending == null) {
            return true; // 已确定（或不存在）：无需对账
        }
        Independence independence = resolve(pending.assignmentId(), pending.studentId(), pending.revision());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant occurred = store.findReconcileTarget(evidenceId).map(t -> t.occurredAt()).orElse(now);
        if (occurred == null) {
            occurred = now;
        }

        String independenceValue = independence.value();
        String basis = independence.basis();
        int resolved = independence.resolved();
        Integer hintLevel = independence.hintLevel();

        if (resolved == 0) {
            // 仍在窗口内：保持临时态，等提交到达
            if (now.isBefore(occurred.plus(pendingDays, ChronoUnit.DAYS))) {
                return false;
            }
            independenceValue = UNKNOWN;
            basis = BASIS_WINDOW_EXPIRED;
            resolved = 1;
            hintLevel = null;
        }
        String quality = qualityOf(Outcome.fromValue(pending.outcome()), independenceValue, null);
        if (resolved == 1 && UNKNOWN.equals(independenceValue) && !BASIS_WINDOW_EXPIRED.equals(basis)) {
            quality = Q_UNKNOWN;
        }

        int updated = store.reconcile(evidenceId, independenceValue, basis, hintLevel, quality,
                independence.submissionId(), now);
        if (updated == 1) {
            return true;
        }

        // 0 行：区分三种原因
        var target = store.findReconcileTarget(evidenceId).orElse(null);
        if (target == null) {
            return true; // 行已不存在
        }
        if (target.resolved() == 1) {
            return true; // 已由他人处理（幂等）
        }
        // 剩余原因：submission_id 不匹配（已有值且与本次不同）
        LOG.warn("Evidence reconcile skipped evidenceId={} reason=submission_id_mismatch existing={} incoming={}",
                evidenceId, target.submissionId(), independence.submissionId());
        return false;
    }

    // ------------------------------------------------------------------
    // 独立性推导
    // ------------------------------------------------------------------

    public record Independence(String value, String basis, int resolved, Integer hintLevel, String submissionId) {}

    Independence resolve(String assignmentId, String studentId, int revision) {
        SubmissionRow submission = store.findSubmission(assignmentId, studentId, revision).orElse(null);
        if (submission == null) {
            return new Independence(UNKNOWN, BASIS_PENDING, 0, null, null);
        }
        Instant submittedAt = submission.submittedAt();
        if (store.hasHelpReplyBefore(assignmentId, studentId, submittedAt)) {
            int hint = store.highestHintLevelBefore(assignmentId, studentId, revision, submittedAt);
            return new Independence(ASSISTED, BASIS_HELP, 1, hint > 0 ? hint : null, submission.id());
        }
        int hint = store.highestHintLevelBefore(assignmentId, studentId, revision, submittedAt);
        if (hint > 0) {
            return new Independence(HINTED, BASIS_HINT, 1, hint, submission.id());
        }
        if (submission.aiPolicyId() == null) {
            return new Independence(UNKNOWN, BASIS_POLICY_UNAVAILABLE, 1, null, submission.id());
        }
        if (!store.policyEnabled(submission.aiPolicyId())) {
            return new Independence(UNKNOWN, BASIS_POLICY_DISABLED, 1, null, submission.id());
        }
        return new Independence(UNASSISTED, BASIS_NO_HINT, 1, 0, submission.id());
    }

    // ------------------------------------------------------------------
    // 判定与质量
    // ------------------------------------------------------------------

    enum Outcome {
        CORRECT("correct"), WRONG("wrong"), NOT_APPLICABLE("not_applicable");
        private final String value;
        Outcome(String value) { this.value = value; }
        String value() { return value; }
        static Outcome fromValue(String value) {
            for (Outcome outcome : values()) {
                if (outcome.value.equals(value)) return outcome;
            }
            return NOT_APPLICABLE;
        }
    }

    private Outcome outcomeOf(CheckRow check) {
        if (check.error() != null) {
            return Outcome.NOT_APPLICABLE;
        }
        Map<String, Object> result = readMap(check.result());
        if (result == null) {
            return Outcome.NOT_APPLICABLE;
        }
        int passed = number(result.get("passed"));
        int total = number(result.get("total"));
        if (total <= 0) {
            return Outcome.NOT_APPLICABLE;
        }
        return passed == total ? Outcome.CORRECT : Outcome.WRONG;
    }

    private String qualityOf(Outcome outcome, Independence independence, String errorClass) {
        if (errorClass != null && isExecutionError(errorClass)) {
            return Q_INVALID_EXECUTION;
        }
        if (outcome == Outcome.NOT_APPLICABLE) {
            return Q_INVALID_EXECUTION;
        }
        return switch (independence.value()) {
            case UNASSISTED -> Q_VALID_UNASSISTED;
            case HINTED -> outcome == Outcome.CORRECT ? Q_HINTED_CORRECT : Q_HINTED_WRONG;
            case ASSISTED -> outcome == Outcome.CORRECT ? Q_ASSISTED_CORRECT : Q_ASSISTED_WRONG;
            default -> Q_UNKNOWN;
        };
    }

    private String qualityOf(Outcome outcome, String independence, String errorClass) {
        Independence wrapper = new Independence(independence, BASIS_ERROR, 1, null, null);
        return qualityOf(outcome, wrapper, errorClass);
    }

    private static boolean isExecutionError(String errorClass) {
        return "RESOURCE_LIMIT".equals(errorClass) || "EXECUTION_TIMEOUT".equals(errorClass)
                || "RUNNER_UNAVAILABLE".equals(errorClass);
    }

    private String errorClassOf(CheckRow check, Snapshot snapshot) {
        if (check.error() != null) {
            Map<String, Object> error = readMap(check.error());
            String code = error == null ? null : String.valueOf(error.get("code"));
            if (code == null) return "UNKNOWN";
            return switch (code) {
                case "RESOURCE_LIMIT", "EXECUTION_TIMEOUT", "RUNNER_UNAVAILABLE" -> code;
                default -> "UNKNOWN";
            };
        }
        Map<String, Object> result = readMap(check.result());
        if (result == null || !(result.get("items") instanceof List<?> items)) {
            return null;
        }
        Map<String, Object> config = readMap(snapshot.rulesJson());
        Map<String, String> checkByRule = ruleChecks(config);
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> row) || !"fail".equals(String.valueOf(row.get("status")))) {
                continue;
            }
            String ruleId = String.valueOf(row.get("ruleId"));
            String kind = checkByRule.getOrDefault(ruleId, "sql.result".equals(ruleId) ? "sql" : null);
            if (kind == null) {
                return "UNKNOWN";
            }
            return switch (kind) {
                case "exists" -> "MISSING_ELEMENT";
                case "text" -> "TEXT_MISMATCH";
                case "css" -> "CSS_MISMATCH";
                case "sql" -> "SQL_RESULT_MISMATCH";
                default -> "UNKNOWN";
            };
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> ruleChecks(Map<String, Object> config) {
        var map = new java.util.HashMap<String, String>();
        if (config == null || !(config.get("rules") instanceof List<?> rules)) {
            return map;
        }
        for (Object rule : rules) {
            if (rule instanceof Map<?, ?> row && row.get("id") != null && row.get("check") != null) {
                map.put(String.valueOf(row.get("id")), String.valueOf(row.get("check")));
            }
        }
        return map;
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    static boolean newerThan(int revision, int policyVersion, int otherRevision, int otherPolicyVersion) {
        if (revision != otherRevision) {
            return revision > otherRevision;
        }
        return policyVersion > otherPolicyVersion;
    }

    private int totalRules(CheckRow check) {
        Map<String, Object> result = readMap(check.result());
        int total = result == null ? 0 : number(result.get("total"));
        return Math.max(total, 1);
    }

    private List<String> failedRuleIds(CheckRow check) {
        var failed = new ArrayList<String>();
        Map<String, Object> result = readMap(check.result());
        if (result == null || !(result.get("items") instanceof List<?> items)) {
            return failed;
        }
        for (Object item : items) {
            if (item instanceof Map<?, ?> row && "fail".equals(String.valueOf(row.get("status")))) {
                failed.add(String.valueOf(row.get("ruleId")));
            }
        }
        return failed;
    }

    private static int number(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    private Map<String, Object> readMap(String text) {
        return store.readMap(text);
    }

    private String toJson(Object value) {
        return store.toJson(value);
    }

    private static String key(String kind, String id) {
        return kind + ":" + id;
    }
}
