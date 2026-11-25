package com.learningplatform.modules.analytics;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.ObjectMapper;

/**
 * 判题证据链的存储层（JdbcTemplate，与 {@code CheckStore} 同风格）。
 *
 * <p>职责边界：只做 SQL，不做业务判断。事务由 {@link AnswerEvidenceService} 持有。</p>
 */
@Repository
public class AnswerEvidenceStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AnswerEvidenceStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ------------------------------------------------------------------
    // check_rule_snapshot
    // ------------------------------------------------------------------

    public void insertSnapshot(String checkId, String assignmentId, String studentId, int revision,
                               int policyVersion, String checkerVersion, String primaryKnowledgePointId,
                               String rulesJson, String ruleSetHash, int totalRules, Instant now) {
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, checkId, assignmentId, studentId, revision, policyVersion, checkerVersion,
                primaryKnowledgePointId, rulesJson, ruleSetHash, totalRules, sqlTime(now));
    }

    public Optional<Snapshot> findSnapshot(String checkId) {
        return jdbc.query("""
                SELECT assignment_check_id, assignment_id, student_id, workspace_revision, policy_version,
                       checker_version, primary_knowledge_point_id, rules_json, rule_set_hash, total_rules
                FROM check_rule_snapshot WHERE assignment_check_id=?
                """, (row, index) -> new Snapshot(
                row.getString("assignment_check_id"), row.getString("assignment_id"), row.getString("student_id"),
                row.getInt("workspace_revision"), row.getInt("policy_version"), row.getString("checker_version"),
                row.getString("primary_knowledge_point_id"), row.getString("rules_json"),
                row.getString("rule_set_hash"), row.getInt("total_rules")), checkId)
                .stream().findFirst();
    }

    /** 判题任务创建时的主知识点（V21 回填 + 服务层保证每作业至多一个）。 */
    public Optional<String> primaryKnowledgePointOf(String assignmentId) {
        return jdbc.query("""
                SELECT knowledge_point_id FROM assignment_knowledge_points
                WHERE assignment_id=? AND is_primary=1 LIMIT 1
                """, (row, index) -> row.getString(1), assignmentId).stream().findFirst();
    }

    // ------------------------------------------------------------------
    // assignment_checks / submissions / 辅导与求助
    // ------------------------------------------------------------------

    public Optional<CheckRow> findCheck(String checkId) {
        return jdbc.query("""
                SELECT c.id, c.assignment_id, a.offering_id, c.student_id, c.workspace_revision,
                       c.policy_version, c.checker_version, c.status, c.result, c.error
                FROM assignment_checks c JOIN assignments a ON a.id=c.assignment_id WHERE c.id=?
                """, (row, index) -> new CheckRow(
                row.getString("id"), row.getString("assignment_id"), row.getString("offering_id"),
                row.getString("student_id"), row.getInt("workspace_revision"), row.getInt("policy_version"),
                row.getString("checker_version"), row.getString("status"), row.getString("result"),
                row.getString("error")), checkId)
                .stream().findFirst();
    }

    public Optional<SubmissionRow> findSubmission(String assignmentId, String studentId, int revision) {
        return jdbc.query("""
                SELECT id, submitted_at, ai_policy_id FROM submissions
                WHERE assignment_id=? AND student_id=? AND workspace_revision=?
                """, (row, index) -> new SubmissionRow(
                row.getString("id"), instant(row, "submitted_at"), row.getString("ai_policy_id")),
                assignmentId, studentId, revision).stream().findFirst();
    }

    public boolean hasHelpReplyBefore(String assignmentId, String studentId, Instant before) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM help_replies r
                JOIN help_requests h ON h.id=r.help_request_id
                WHERE h.assignment_id=? AND h.student_id=? AND r.created_at < ?
                """, Integer.class, assignmentId, studentId, sqlTime(before));
        return count != null && count > 0;
    }

    /** 提交前已交付的最高提示层级；无提示返回 0。 */
    public int highestHintLevelBefore(String assignmentId, String studentId, int maxRevision, Instant before) {
        Integer level = jdbc.queryForObject("""
                SELECT COALESCE(MAX(hint_level),0) FROM tutoring_requests
                WHERE assignment_id=? AND student_id=? AND status='completed'
                  AND workspace_revision IS NOT NULL AND workspace_revision <= ?
                  AND completed_at < ?
                """, Integer.class, assignmentId, studentId, maxRevision, sqlTime(before));
        return level == null ? 0 : level;
    }

    /** 提交时生效的 AI 政策是否启用；政策行不存在或未启用返回 false。 */
    public boolean policyEnabled(String aiPolicyId) {
        if (aiPolicyId == null) {
            return false;
        }
        Integer enabled = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ai_policies
                WHERE id=? AND JSON_UNQUOTE(JSON_EXTRACT(config,'$.enabled'))='true'
                """, Integer.class, aiPolicyId);
        return enabled != null && enabled > 0;
    }

    // ------------------------------------------------------------------
    // answer_evidence
    // ------------------------------------------------------------------

    public boolean evidenceExists(String checkId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", Integer.class, checkId);
        return count != null && count > 0;
    }

    /** 当前证据（含排序所需的 revision 与 policy_version）；不存在返回 empty。FOR UPDATE 由服务层按需调用。 */
    public Optional<CurrentEvidence> findCurrent(String studentId, String assignmentId, String knowledgePointId,
                                                 boolean forUpdate) {
        String sql = """
                SELECT id, workspace_revision, policy_version FROM answer_evidence
                WHERE student_id=? AND assignment_id=? AND knowledge_point_id=? AND is_current=1
                """ + (forUpdate ? " FOR UPDATE" : "");
        return jdbc.query(sql, (row, index) -> new CurrentEvidence(
                row.getString("id"), row.getInt("workspace_revision"), row.getInt("policy_version")),
                studentId, assignmentId, knowledgePointId).stream().findFirst();
    }

    public void supersede(String evidenceId, Instant now) {
        jdbc.update("UPDATE answer_evidence SET is_current=0 WHERE id=? AND is_current=1", evidenceId);
    }

    public void insertEvidence(NewEvidence e) {
        jdbc.update("""
                INSERT INTO answer_evidence(id,student_id,offering_id,assignment_id,knowledge_point_id,
                    submission_id,assignment_check_id,workspace_revision,policy_version,checker_version,
                    rule_set_hash,total_rules,failed_rules,failed_rule_ids,outcome,error_class,
                    independence,initial_independence,independence_basis,independence_resolved,resolved_at,
                    hint_level,evidence_quality,is_current,occurred_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, e.id(), e.studentId(), e.offeringId(), e.assignmentId(), e.knowledgePointId(),
                e.submissionId(), e.checkId(), e.revision(), e.policyVersion(), e.checkerVersion(),
                e.ruleSetHash(), e.totalRules(), e.failedRules(), e.failedRuleIds(), e.outcome(), e.errorClass(),
                e.independence(), e.independence(), e.basis(), e.resolved(), e.resolvedAt() == null ? null : sqlTime(e.resolvedAt()),
                e.hintLevel(), e.quality(), e.current() ? 1 : 0, sqlTime(e.occurredAt()));
    }

    /**
     * 对账：7 列原子更新。
     *
     * <p>守卫：{@code independence_resolved=0}（幂等）与
     * {@code submission_id IS NULL OR submission_id=new}（不得改写成其它提交）。
     * 返回影响行数——<b>调用方必须区分 0 行的三种原因</b>。</p>
     */
    public int reconcile(String evidenceId, String independence, String basis, Integer hintLevel,
                         String quality, String submissionId, Instant now) {
        return jdbc.update("""
                UPDATE answer_evidence
                SET independence=?, independence_basis=?, independence_resolved=1, resolved_at=?,
                    hint_level=?, evidence_quality=?, submission_id=?
                WHERE id=?
                  AND independence_resolved=0
                  AND (submission_id IS NULL OR submission_id=?)
                """, independence, basis, sqlTime(now), hintLevel, quality, submissionId, evidenceId, submissionId);
    }

    /** 区分 0 行的原因：返回现状供服务层判定。 */
    public Optional<ReconcileTarget> findReconcileTarget(String evidenceId) {
        return jdbc.query("""
                SELECT id, student_id, assignment_id, knowledge_point_id, submission_id, workspace_revision,
                       independence_resolved, occurred_at
                FROM answer_evidence WHERE id=?
                """, (row, index) -> new ReconcileTarget(
                row.getString("id"), row.getString("student_id"), row.getString("assignment_id"),
                row.getString("knowledge_point_id"), row.getString("submission_id"),
                row.getInt("workspace_revision"), row.getInt("independence_resolved"),
                instant(row, "occurred_at")), evidenceId)
                .stream().findFirst();
    }

    public Optional<PendingEvidence> findPending(String evidenceId) {
        return jdbc.query("""
                SELECT id, student_id, assignment_id, knowledge_point_id, assignment_check_id,
                       workspace_revision, outcome, error_class
                FROM answer_evidence WHERE id=? AND independence_resolved=0
                """, (row, index) -> new PendingEvidence(
                row.getString("id"), row.getString("student_id"), row.getString("assignment_id"),
                row.getString("knowledge_point_id"), row.getString("assignment_check_id"),
                row.getInt("workspace_revision"), row.getString("outcome"), row.getString("error_class")),
                evidenceId).stream().findFirst();
    }

    // ------------------------------------------------------------------
    // evidence_task_failure
    // ------------------------------------------------------------------

    public Optional<FailureState> findFailure(String taskKey) {
        return jdbc.query("""
                SELECT task_key, attempts, next_attempt_at, quarantined
                FROM evidence_task_failure WHERE task_key=?
                """, (row, index) -> new FailureState(
                row.getString("task_key"), row.getInt("attempts"),
                instant(row, "next_attempt_at"), row.getInt("quarantined")), taskKey)
                .stream().findFirst();
    }

    /** 记录一次失败：attempts+1，按 2^(n-1) 分钟退避（封顶 60），达到阈值则隔离。 */
    public void recordFailure(String taskKey, String taskKind, String errorCode, Instant now,
                              int maxAttempts) {
        FailureState current = findFailure(taskKey).orElse(null);
        int attempts = (current == null ? 0 : current.attempts()) + 1;
        long delayMinutes = Math.min(60L, 1L << Math.min(attempts - 1, 6));
        Instant next = now.plusSeconds(delayMinutes * 60);
        int quarantined = attempts >= maxAttempts ? 1 : 0;
        if (current == null) {
            jdbc.update("""
                    INSERT INTO evidence_task_failure(task_key,task_kind,attempts,last_error_at,next_attempt_at,
                        last_error_code,quarantined,created_at,updated_at)
                    VALUES(?,?,?,?,?,?,?,?,?)
                    """, taskKey, taskKind, attempts, sqlTime(now), sqlTime(next), errorCode, quarantined,
                    sqlTime(now), sqlTime(now));
        } else {
            jdbc.update("""
                    UPDATE evidence_task_failure
                    SET attempts=?, last_error_at=?, next_attempt_at=?, last_error_code=?, quarantined=?, updated_at=?
                    WHERE task_key=?
                    """, attempts, sqlTime(now), sqlTime(next), errorCode, quarantined, sqlTime(now), taskKey);
        }
    }

    /** 成功后结算：删除失败状态（不存在也不报错）。 */
    public void clearFailure(String taskKey) {
        jdbc.update("DELETE FROM evidence_task_failure WHERE task_key=?", taskKey);
    }

    /** 运维入口：重置被隔离的任务，使其重新参与扫描。 */
    public int resetFailure(String taskKey, Instant now) {
        return jdbc.update("""
                UPDATE evidence_task_failure
                SET attempts=0, quarantined=0, next_attempt_at=?, updated_at=?
                WHERE task_key=?
                """, sqlTime(now), sqlTime(now), taskKey);
    }

    /**
     * 快照缺失（永久不可自动恢复）的判题数量。
     *
     * <p>这些记录的 {@code task_kind='snapshot'} 且 {@code quarantined=1}：
     * 判题本身已完成，但当时的规则快照没能落盘，因此**永远无法**产出学习证据。
     * 不补造快照、不重试，只作为可查询的缺失统计暴露给运维。</p>
     */
    public int snapshotMissingCount() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM evidence_task_failure WHERE task_kind='snapshot' AND quarantined=1",
                Integer.class);
        return count == null ? 0 : count;
    }

    public int quarantinedCount() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM evidence_task_failure WHERE quarantined=1", Integer.class);
        return count == null ? 0 : count;
    }

    // ------------------------------------------------------------------
    // 扫描
    // ------------------------------------------------------------------

    /** 职责 1：已完成、有快照、有主知识点、尚无证据，且未隔离、已到期的判题。 */
    public List<String> backfillCandidates(Instant now, int limit) {
        return jdbc.queryForList("""
                SELECT c.id FROM assignment_checks c
                JOIN check_rule_snapshot s ON s.assignment_check_id=c.id
                LEFT JOIN evidence_task_failure f ON f.task_key=CONCAT('write:',c.id)
                WHERE c.status='completed' AND c.result IS NOT NULL
                  AND s.primary_knowledge_point_id IS NOT NULL
                  AND NOT EXISTS (SELECT 1 FROM answer_evidence e WHERE e.assignment_check_id=c.id)
                  AND COALESCE(f.quarantined,0)=0
                  AND COALESCE(f.next_attempt_at, '1970-01-01 00:00:00') <= ?
                ORDER BY COALESCE(f.next_attempt_at,c.completed_at) ASC, c.completed_at ASC, c.id ASC
                LIMIT ?
                """, String.class, sqlTime(now), limit);
    }

    /** 职责 2：仍未确定的临时态证据，且未隔离、已到期。 */
    public List<String> reconcileCandidates(Instant now, int limit) {
        return jdbc.queryForList("""
                SELECT e.id FROM answer_evidence e
                LEFT JOIN evidence_task_failure f ON f.task_key=CONCAT('resolve:',e.id)
                WHERE e.independence_resolved=0
                  AND COALESCE(f.quarantined,0)=0
                  AND COALESCE(f.next_attempt_at, '1970-01-01 00:00:00') <= ?
                ORDER BY COALESCE(f.next_attempt_at,e.occurred_at) ASC, e.occurred_at ASC, e.id ASC
                LIMIT ?
                """, String.class, sqlTime(now), limit);
    }

    // ------------------------------------------------------------------
    // 学生只读查询（T3）
    // ------------------------------------------------------------------

    /**
     * 学习证据汇总：判题结果 × 辅导介入 的 3×3 矩阵。
     *
     * <p>口径约定（与《可行性评估 v2》一致）：</p>
     * <ul>
     *   <li>按 {@code answer_evidence} **行**计数，不 JOIN 辅导事件表 → 一条证据只入一格</li>
     *   <li>九格一律 {@code COALESCE(SUM(CASE …),0)}：空集时 {@code SUM} 返回 NULL</li>
     *   <li>{@code total} 用 {@code COUNT(*)}（空集返回 0，不是 NULL）</li>
     *   <li>{@code unresolvedCount} 独立统计，不参与九格求和；由
     *       {@code ck_answer_evidence_provisional} 保证它只可能落在 unknown 列</li>
     *   <li>过滤条件与 {@link #listForStudent} 完全一致（同源），因此筛选与分页口径一致</li>
     * </ul>
     */
    public Map<String, Object> summaryForStudent(String studentId, String knowledgePointId) {
        String filter = knowledgePointId == null ? "" : " AND knowledge_point_id=? ";
        var args = new java.util.ArrayList<Object>();
        args.add(studentId);
        if (knowledgePointId != null) {
            args.add(knowledgePointId);
        }
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT
                  COALESCE(SUM(CASE WHEN outcome='correct'        AND independence='unassisted'            THEN 1 ELSE 0 END),0) AS passedUnobserved,
                  COALESCE(SUM(CASE WHEN outcome='correct'        AND independence IN ('hinted','assisted') THEN 1 ELSE 0 END),0) AS passedObserved,
                  COALESCE(SUM(CASE WHEN outcome='correct'        AND independence='unknown'               THEN 1 ELSE 0 END),0) AS passedUnknown,
                  COALESCE(SUM(CASE WHEN outcome='wrong'          AND independence='unassisted'            THEN 1 ELSE 0 END),0) AS failedUnobserved,
                  COALESCE(SUM(CASE WHEN outcome='wrong'          AND independence IN ('hinted','assisted') THEN 1 ELSE 0 END),0) AS failedObserved,
                  COALESCE(SUM(CASE WHEN outcome='wrong'          AND independence='unknown'               THEN 1 ELSE 0 END),0) AS failedUnknown,
                  COALESCE(SUM(CASE WHEN outcome='not_applicable' AND independence='unassisted'            THEN 1 ELSE 0 END),0) AS invalidUnobserved,
                  COALESCE(SUM(CASE WHEN outcome='not_applicable' AND independence IN ('hinted','assisted') THEN 1 ELSE 0 END),0) AS invalidObserved,
                  COALESCE(SUM(CASE WHEN outcome='not_applicable' AND independence='unknown'               THEN 1 ELSE 0 END),0) AS invalidUnknown,
                  COUNT(*) AS total,
                  COALESCE(SUM(CASE WHEN independence='unassisted' AND outcome='correct' THEN 1 ELSE 0 END),0) AS unassistedCorrect,
                  COALESCE(SUM(CASE WHEN independence='unassisted' AND outcome='wrong'   THEN 1 ELSE 0 END),0) AS unassistedWrong,
                  COALESCE(SUM(CASE WHEN independence='hinted'     AND outcome='correct' THEN 1 ELSE 0 END),0) AS hintedCorrect,
                  COALESCE(SUM(CASE WHEN independence='unknown' THEN 1 ELSE 0 END),0) AS unknownIndependenceCount,
                  COALESCE(SUM(CASE WHEN independence_resolved=0 THEN 1 ELSE 0 END),0) AS unresolvedCount
                FROM answer_evidence WHERE student_id=? AND is_current=1
                """ + filter, args.toArray());

        var matrix = new java.util.LinkedHashMap<String, Object>();
        for (String key : MATRIX_KEYS) {
            matrix.put(key, row.get(key));
        }
        matrix.put("total", row.get("total"));

        var summary = new java.util.LinkedHashMap<String, Object>();
        summary.put("matrix", matrix);
        summary.put("unresolvedCount", row.get("unresolvedCount"));
        // 兼容字段：保留至 T5 之后，调用方应改用 matrix。
        summary.put("unassistedCorrect", row.get("unassistedCorrect"));
        summary.put("unassistedWrong", row.get("unassistedWrong"));
        summary.put("hintedCorrect", row.get("hintedCorrect"));
        summary.put("unknownIndependenceCount", row.get("unknownIndependenceCount"));
        return summary;
    }

    /** 矩阵九格键，顺序与契约一致。 */
    static final List<String> MATRIX_KEYS = List.of(
            "passedUnobserved", "passedObserved", "passedUnknown",
            "failedUnobserved", "failedObserved", "failedUnknown",
            "invalidUnobserved", "invalidObserved", "invalidUnknown");
    public List<Map<String, Object>> listForStudent(String studentId, String knowledgePointId,
                                                   int offset, int limit) {
        String filter = knowledgePointId == null ? "" : " AND e.knowledge_point_id=? ";
        var args = new java.util.ArrayList<Object>();
        args.add(studentId);
        if (knowledgePointId != null) {
            args.add(knowledgePointId);
        }
        args.add(limit);
        args.add(offset);
        return jdbc.queryForList("""
                SELECT e.id, e.knowledge_point_id, k.title AS knowledge_point_title,
                       e.assignment_id, s.assignment_title_snapshot AS assignment_title,
                       e.outcome, e.independence, e.independence_basis, e.independence_resolved,
                       e.evidence_quality, e.failed_rule_ids, e.error_class,
                       e.workspace_revision, e.occurred_at
                FROM answer_evidence e
                LEFT JOIN knowledge_points k ON k.id=e.knowledge_point_id
                LEFT JOIN submissions s ON s.id=e.submission_id
                WHERE e.student_id=? AND e.is_current=1
                """ + filter + " ORDER BY e.occurred_at DESC, e.id DESC LIMIT ? OFFSET ?",
                args.toArray());
    }

    public int countForStudent(String studentId, String knowledgePointId) {
        if (knowledgePointId == null) {
            Integer count = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM answer_evidence WHERE student_id=? AND is_current=1",
                    Integer.class, studentId);
            return count == null ? 0 : count;
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM answer_evidence
                WHERE student_id=? AND is_current=1 AND knowledge_point_id=?
                """, Integer.class, studentId, knowledgePointId);
        return count == null ? 0 : count;
    }

    // ------------------------------------------------------------------
    // 记录与工具
    // ------------------------------------------------------------------

    public record Snapshot(String checkId, String assignmentId, String studentId, int revision, int policyVersion,
                           String checkerVersion, String primaryKnowledgePointId, String rulesJson,
                           String ruleSetHash, int totalRules) {}

    public record CheckRow(String id, String assignmentId, String offeringId, String studentId, int revision,
                           int policyVersion, String checkerVersion, String status, String result, String error) {}

    public record SubmissionRow(String id, Instant submittedAt, String aiPolicyId) {}

    public record CurrentEvidence(String id, int revision, int policyVersion) {}

    public record ReconcileTarget(String id, String studentId, String assignmentId, String knowledgePointId,
                                  String submissionId, int revision, int resolved, Instant occurredAt) {}

    public record PendingEvidence(String id, String studentId, String assignmentId, String knowledgePointId,
                                  String checkId, int revision, String outcome, String errorClass) {}

    public record FailureState(String taskKey, int attempts, Instant nextAttemptAt, int quarantined) {}

    public record NewEvidence(String id, String studentId, String offeringId, String assignmentId,
                              String knowledgePointId, String submissionId, String checkId, int revision,
                              int policyVersion, String checkerVersion, String ruleSetHash, int totalRules,
                              int failedRules, String failedRuleIds, String outcome, String errorClass,
                              String independence, String basis, int resolved, Instant resolvedAt,
                              Integer hintLevel, String quality, boolean current, Instant occurredAt) {}

    /** 读 JSON 文本为 Map（判题结果与规则的解析辅助）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> readMap(String text) {
        return text == null ? null : json.readValue(text, Map.class);
    }

    /** 读取 JSON 数组列（如 failed_rule_ids）。 */
    @SuppressWarnings("unchecked")
    public java.util.List<Object> readList(String text) {
        return text == null ? null : json.readValue(text, java.util.List.class);
    }

    public String toJson(Object value) {
        return json.writeValueAsString(value);
    }

    static LocalDateTime sqlTime(Instant value) {
        return LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    static Instant instant(java.sql.ResultSet row, String column) throws java.sql.SQLException {
        LocalDateTime value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
