package com.learningplatform.modules.checks;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.analytics.AnswerEvidenceService;
import com.learningplatform.modules.analytics.AnswerEvidenceStore;
import com.learningplatform.modules.analytics.EvidenceBackfillWorker;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 判题证据生产链路的端到端验证（T2）。
 *
 * <p><b>链路是真实的</b>：{@code enqueue → 快照 → worker.execute（真实 lms-web-check:1 容器执行判题）
 * → 证据写入 → 提交后对账}。测试不伪造 {@code assignment_checks.result}。</p>
 *
 * <p>覆盖：</p>
 * <ul>
 *   <li>快照在 enqueue 时落盘，且主知识点被冻结</li>
 *   <li>无提交时证据为临时态（{@code resolved=0}, {@code no_submission_pending}）</li>
 *   <li>提交后对账把 7 列一次更新（含 {@code submission_id} 补链）</li>
 *   <li>旧 revision 后到不抢占 current</li>
 *   <li>映射变更不影响已冻结的历史归属</li>
 * </ul>
 */
@Testcontainers
class AnswerEvidenceChainIT {

    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String KP_PRIMARY = "00000000-0000-4000-8000-000000000510";
    private static final String AI_POLICY = "00000000-0000-4000-8000-000000000710";
    private static final String STUDENT = UUID.randomUUID().toString();
    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("answer_evidence_chain")
            .withUsername("chain_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static JdbcTemplate jdbc;
    private static CheckStore checks;
    private static CheckRuleSnapshotStore snapshots;
    private static AnswerEvidenceStore evidenceStore;
    private static AnswerEvidenceService evidenceService;
    private static EvidenceBackfillWorker worker;

    @BeforeAll
    static void setUp() {
        var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var tx = new TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(dataSource));
        checks = new CheckStore(jdbc, JSON);
        snapshots = new CheckRuleSnapshotStore(jdbc, JSON, clock, true);
        evidenceStore = new AnswerEvidenceStore(jdbc, JSON);
        evidenceService = new AnswerEvidenceService(evidenceStore, null, clock,
                new org.springframework.jdbc.support.JdbcTransactionManager(dataSource), true, 30, 8);
        worker = new EvidenceBackfillWorker(evidenceStore, evidenceService, clock, true, true, true, 200);
        seedStudent();
    }

    private static void seedStudent() {
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'链路学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, STUDENT, "chain." + STUDENT.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, STUDENT);
    }

    /**
     * 每个用例独占一个干净的判题状态：{@code uk_check_policy_revision} 保证
     * (assignment, student, revision, policy_version) 只能有一条 check，跨用例复用同一 revision 会撞键。
     */
    @org.junit.jupiter.api.BeforeEach
    void resetCheckState() {
        jdbc.update("DELETE FROM answer_evidence WHERE student_id=?", STUDENT);
        jdbc.update("DELETE FROM check_rule_snapshot WHERE student_id=?", STUDENT);
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE student_id=?", STUDENT);
        jdbc.update("DELETE FROM submissions WHERE student_id=?", STUDENT);
        jdbc.update("DELETE FROM workspaces WHERE student_id=?", STUDENT);
        jdbc.update("DELETE FROM learning_events WHERE user_id=?", STUDENT);
    }

    /** enqueue + 快照 + 真实执行，返回 checkId。 */
    private String runRealCheck(int revision) {
        String checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,?,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                ON DUPLICATE KEY UPDATE revision=VALUES(revision)
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, STUDENT, revision);
        CheckStore.Policy policy = checks.policy(ASSIGNMENT);
        Map<String, String> files = new HashMap<>();
        jdbc.query("SELECT file_path,content FROM assignment_initial_files WHERE assignment_id=?",
                r -> { files.put(r.getString(1), r.getString(2)); }, ASSIGNMENT);
        checks.enqueue(checkId, ASSIGNMENT, STUDENT, revision, policy, files, NOW);
        snapshots.record(checkId, ASSIGNMENT, STUDENT, revision, policy,
                checks.checkerVersion(checkId), checks.primaryKnowledgePoint(ASSIGNMENT));
        new CheckWorker(checks, new CheckRunner(JSON, "lms-web-check:1", "lms-sql-check:1"),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC), true, evidenceService).execute(checkId);
        return checkId;
    }

    @Test
    @DisplayName("真实判题 → 快照冻结主知识点 → 无提交时证据为临时态")
    void realCheckProducesProvisionalEvidence() {
        String checkId = runRealCheck(1);

        assertThat(jdbc.queryForObject(
                "SELECT primary_knowledge_point_id FROM check_rule_snapshot WHERE assignment_check_id=?",
                String.class, checkId)).isEqualTo(KP_PRIMARY);
        assertThat(jdbc.queryForObject(
                "SELECT rule_set_hash FROM check_rule_snapshot WHERE assignment_check_id=?",
                String.class, checkId)).hasSize(64);

        assertThat(jdbc.queryForObject(
                "SELECT knowledge_point_id FROM answer_evidence WHERE assignment_check_id=?",
                String.class, checkId)).isEqualTo(KP_PRIMARY);
        assertThat(jdbc.queryForObject(
                "SELECT independence FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId))
                .isEqualTo("unknown");
        assertThat(jdbc.queryForObject(
                "SELECT independence_basis FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId))
                .isEqualTo("no_submission_pending");
        assertThat(jdbc.queryForObject(
                "SELECT independence_resolved FROM answer_evidence WHERE assignment_check_id=?", Integer.class, checkId))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT submission_id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId))
                .isNull();
        // 真实执行后判题本身必须是 completed（不是 error）
        assertThat(jdbc.queryForObject(
                "SELECT status FROM assignment_checks WHERE id=?", String.class, checkId)).isEqualTo("completed");
    }

    @Test
    @DisplayName("提交后对账：7 列一次更新，submission_id 被补链")
    void reconcileFillsSevenColumns() {
        String checkId = runRealCheck(1);
        String evidenceId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);

        // 该 revision 的提交（ai_policy_id 指向已启用的政策，避免被判为 policy_unavailable）
        String submissionId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO submissions(id,offering_id,assignment_id,workspace_id,student_id,attempt_no,
                    workspace_revision,reflection,content_version,assignment_title_snapshot,max_score_snapshot,
                    ai_policy_id,due_at_snapshot,submitted_at,is_late,is_current,created_at)
                SELECT ?,?,?,w.id,?,1,1,'x',1,'A',100.00,?,'2027-06-30 00:00:00',?,0,1,?
                FROM workspaces w WHERE w.assignment_id=? AND w.student_id=?
                """, submissionId, OFFERING, ASSIGNMENT, STUDENT, AI_POLICY,
                java.sql.Timestamp.from(NOW.plusSeconds(60)), java.sql.Timestamp.from(NOW.plusSeconds(60)),
                ASSIGNMENT, STUDENT);

        evidenceService.reconcile(evidenceId);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT independence, independence_basis, independence_resolved, hint_level,
                       evidence_quality, submission_id, initial_independence
                FROM answer_evidence WHERE id=?
                """, evidenceId);
        assertThat(row.get("independence")).isEqualTo("unassisted");
        assertThat(row.get("independence_basis")).isEqualTo("no_hint_policy_enabled_at_submit");
        assertThat(row.get("independence_resolved")).isEqualTo(1);
        assertThat(row.get("hint_level")).isEqualTo(0);
        assertThat(row.get("evidence_quality")).isEqualTo("valid_unassisted");
        assertThat(row.get("submission_id")).isEqualTo(submissionId);
        assertThat(row.get("initial_independence")).as("首次值必须保留").isEqualTo("unknown");
    }

    @Test
    @DisplayName("真实判题先产生待对账证据，提交后矩阵口径随之改变")
    @SuppressWarnings("unchecked")
    void matrixReflectsRealJudgingThenReconcile() {
        String checkId = runRealCheck(1);

        Map<String, Object> before = (Map<String, Object>) evidenceStore
                .summaryForStudent(STUDENT, null).get("matrix");
        // 真实判题先于提交：只可能落在 unknown 列
        assertThat(((Number) before.get("total")).intValue()).isEqualTo(1);
        assertThat(((Number) before.get("passedUnknown")).intValue()
                + ((Number) before.get("failedUnknown")).intValue()
                + ((Number) before.get("invalidUnknown")).intValue()).isEqualTo(1);
        assertThat(((Number) before.get("passedObserved")).intValue()
                + ((Number) before.get("failedObserved")).intValue()
                + ((Number) before.get("passedUnobserved")).intValue()
                + ((Number) before.get("failedUnobserved")).intValue()).isZero();

        // 学生提交后对账
        jdbc.update("""
                INSERT INTO submissions(id,offering_id,assignment_id,workspace_id,student_id,attempt_no,
                    workspace_revision,reflection,content_version,assignment_title_snapshot,max_score_snapshot,
                    ai_policy_id,due_at_snapshot,submitted_at,is_late,is_current,created_at)
                SELECT ?,?,?,w.id,?,1,1,'x',1,'A',100.00,?,'2027-06-30 00:00:00',?,0,1,?
                FROM workspaces w WHERE w.assignment_id=? AND w.student_id=?
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, STUDENT, AI_POLICY,
                java.sql.Timestamp.from(NOW.plusSeconds(60)), java.sql.Timestamp.from(NOW.plusSeconds(60)),
                ASSIGNMENT, STUDENT);
        String evidenceId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);
        evidenceService.reconcile(evidenceId);

        Map<String, Object> after = (Map<String, Object>) evidenceStore
                .summaryForStudent(STUDENT, null).get("matrix");
        assertThat(((Number) after.get("total")).intValue()).isEqualTo(1);
        // 对账后不再是 unknown，而是进入 unobserved 或 observed 列
        assertThat(((Number) after.get("passedUnknown")).intValue()
                + ((Number) after.get("failedUnknown")).intValue()
                + ((Number) after.get("invalidUnknown")).intValue()).isZero();
        assertThat(((Number) after.get("passedUnobserved")).intValue()
                + ((Number) after.get("failedUnobserved")).intValue()
                + ((Number) after.get("passedObserved")).intValue()
                + ((Number) after.get("failedObserved")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("旧 revision 后到不抢占 current")
    void olderRevisionDoesNotStealCurrent() {
        String newer = runRealCheck(3);
        String older = runRealCheck(2);
        assertThat(jdbc.queryForObject(
                "SELECT is_current FROM answer_evidence WHERE assignment_check_id=?", Integer.class, newer))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT is_current FROM answer_evidence WHERE assignment_check_id=?", Integer.class, older))
                .isZero();
    }

    @Test
    @DisplayName("映射变更不影响已冻结的历史归属")
    void mappingChangeDoesNotRewriteHistory() {
        String checkId = runRealCheck(1);
        // 模拟迁移直接改数据：把主知识点改到 …511
        jdbc.update("UPDATE assignment_knowledge_points SET is_primary=0 WHERE assignment_id=? AND knowledge_point_id=?",
                ASSIGNMENT, KP_PRIMARY);
        jdbc.update("UPDATE assignment_knowledge_points SET is_primary=1 WHERE assignment_id=? AND knowledge_point_id=?",
                ASSIGNMENT, "00000000-0000-4000-8000-000000000511");
        try {
            worker.backfill();
            assertThat(jdbc.queryForObject(
                    "SELECT knowledge_point_id FROM answer_evidence WHERE assignment_check_id=?",
                    String.class, checkId)).isEqualTo(KP_PRIMARY);
        } finally {
            jdbc.update("UPDATE assignment_knowledge_points SET is_primary=0 WHERE assignment_id=?", ASSIGNMENT);
            jdbc.update("UPDATE assignment_knowledge_points SET is_primary=1 WHERE assignment_id=? AND knowledge_point_id=?",
                    ASSIGNMENT, KP_PRIMARY);
        }
    }
}
