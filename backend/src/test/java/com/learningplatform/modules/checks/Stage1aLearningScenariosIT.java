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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.analytics.AnswerEvidenceService;
import com.learningplatform.modules.analytics.AnswerEvidenceStore;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T5-B1 三个学习场景：真实判题容器 + 真实辅导/求助数据 + 真实对账。
 *
 * <p>核心约束：证据必须由系统链路自动产生，**不直接插入 answer_evidence**；
 * 辅导/求助记录按现有外键与政策语义构造，不修改推导规则。</p>
 */
@Testcontainers
class Stage1aLearningScenariosIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final String AI_POLICY = "00000000-0000-4000-8000-000000000710";
    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    /** 故意缺 viewport 声明的 HTML：viewport 规则必然未通过。 */
    private static final String BAD_HTML = """
            <!doctype html>
            <html lang="zh-CN"><head><meta charset="utf-8"><title>我的第一个网页</title></head>
            <body><h1>我的第一个网页</h1><p class="hint">点击按钮后显示提示</p></body></html>
            """;

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_scenarios")
            .withUsername("sc_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static JsonMapper json;
    private static CheckStore checks;
    private static AnswerEvidenceStore store;
    private static AnswerEvidenceService evidence;
    private static JdbcTransactionManager txManager;

    private String student;
    private String teacher;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        json = JsonMapper.builder().build();
        checks = new CheckStore(jdbc, json);
        store = new AnswerEvidenceStore(jdbc, json);
        txManager = new JdbcTransactionManager(ds);
        evidence = new AnswerEvidenceService(store, null, Clock.fixed(NOW, ZoneOffset.UTC), txManager, true, 30, 8);
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM submissions WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM workspaces WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM help_replies");
        jdbc.update("DELETE FROM help_requests");
        jdbc.update("DELETE FROM tutoring_messages");
        jdbc.update("DELETE FROM tutoring_requests");
        jdbc.update("DELETE FROM tutoring_sessions WHERE assignment_id=?", ASSIGNMENT);

        student = seedUser("st.a");
        teacher = seedUserTeacher("st.t");
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, student);
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'teacher','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, teacher);
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, student);
    }

    private String seedUser(String prefix) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'场景学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, prefix + "." + id.substring(0, 8));
        return id;
    }

    private String seedUserTeacher(String prefix) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'场景教师','TEST_ONLY',JSON_ARRAY('teacher'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, prefix + "." + id.substring(0, 8));
        return id;
    }

    // ------------------------------------------------------------------
    // 真实判题（真实容器）
    // ------------------------------------------------------------------

    private String runRealCheck(int revision) {
        String checkId = UUID.randomUUID().toString();
        var policy = checks.policy(ASSIGNMENT);
        var files = new HashMap<String, String>();
        jdbc.query("SELECT file_path,content FROM assignment_initial_files WHERE assignment_id=?",
                rs -> { files.put(rs.getString(1), rs.getString(2)); }, ASSIGNMENT);
        files.put("index.html", BAD_HTML);
        checks.enqueue(checkId, ASSIGNMENT, student, revision, policy, files, NOW);
        // 生产链路由 CheckService.create 在同一事务内写快照；此处手工装配需显式补
        new CheckRuleSnapshotStore(jdbc, json, Clock.fixed(NOW, ZoneOffset.UTC), true)
                .record(checkId, ASSIGNMENT, student, revision, policy,
                        checks.checkerVersion(checkId), checks.primaryKnowledgePoint(ASSIGNMENT));
        new CheckWorker(checks, new CheckRunner(json, "lms-web-check:1", "lms-sql-check:1"),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC), true, evidence).execute(checkId);
        assertThat(jdbc.queryForObject("SELECT status FROM assignment_checks WHERE id=?", String.class, checkId))
                .as("真实判题必须完成").isEqualTo("completed");
        return checkId;
    }

    private void submit(int revision, Instant submittedAt) {
        String workspaceId = jdbc.query("SELECT id FROM workspaces WHERE assignment_id=? AND student_id=?",
                (rs, n) -> rs.getString(1), ASSIGNMENT, student).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("夹具缺少工作区"));
        jdbc.update("""
                INSERT INTO submissions(id,offering_id,assignment_id,workspace_id,student_id,attempt_no,
                    workspace_revision,reflection,content_version,assignment_title_snapshot,max_score_snapshot,
                    ai_policy_id,due_at_snapshot,submitted_at,is_late,is_current,created_at)
                VALUES(?,?,?,?,?,1,?,'x',1,'A',100.00,?,'2027-06-30 00:00:00',?,0,1,?)
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, workspaceId, student, revision,
                AI_POLICY, java.sql.Timestamp.from(submittedAt), java.sql.Timestamp.from(submittedAt));
    }

    private void reconcileAll() {
        new com.learningplatform.modules.analytics.EvidenceBackfillWorker(
                store, evidence, Clock.fixed(Instant.now().plusSeconds(3600), ZoneOffset.UTC),
                true, true, true, 200).scan();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> matrix() {
        return (Map<String, Object>) store.summaryForStudent(student, null).get("matrix");
    }

    private static int cell(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).intValue();
    }

    // ------------------------------------------------------------------
    // B1-1：有提示后未通过
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B1-1 提示后未通过：真实判题未通过 → 待核对 → 对账为 hinted → failedObserved")
    void hintedThenFailed() {
        // 1) 合法的辅导提示：completed，hint_level=2，revision 1，完成时间早于提交
        String sessionId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO tutoring_sessions(id,assignment_id,student_id,status,next_message_sequence,created_at,updated_at)
                VALUES(?,?,?,'active',3,UTC_TIMESTAMP() - INTERVAL 2 HOUR,UTC_TIMESTAMP() - INTERVAL 2 HOUR)
                """, sessionId, ASSIGNMENT, student);
        jdbc.update("""
                INSERT INTO tutoring_requests(id,session_id,student_id,assignment_id,action,content,
                    workspace_revision,hint_level,status,provider_call_count,completed_at,
                    content_expires_at,created_at,updated_at)
                VALUES(?,?,?,?,'next_hint','提示：请在 head 中加入 viewport 声明',1,2,'completed',1,
                    UTC_TIMESTAMP() - INTERVAL 1 HOUR, UTC_TIMESTAMP() + INTERVAL 30 DAY,
                    UTC_TIMESTAMP() - INTERVAL 1 HOUR, UTC_TIMESTAMP() - INTERVAL 1 HOUR)
                """, UUID.randomUUID().toString(), sessionId, student, ASSIGNMENT);

        // 2) 真实判题（未提交）→ 证据为待核对，且尚未确定独立性
        String checkId = runRealCheck(1);
        String evidenceId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);
        assertThat(jdbc.queryForObject("SELECT outcome FROM answer_evidence WHERE id=?", String.class, evidenceId))
                .as("真实判题结果应为未通过").isEqualTo("wrong");
        assertThat(jdbc.queryForObject(
                "SELECT independence_basis FROM answer_evidence WHERE id=?", String.class, evidenceId))
                .isEqualTo("no_submission_pending");

        // 3) 学生提交（时间晚于提示交付）
        submit(1, Instant.now().plusSeconds(300));

        // 4) 对账 → hinted
        reconcileAll();

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT independence, independence_basis, independence_resolved, hint_level,
                       evidence_quality, submission_id, initial_independence, resolved_at
                FROM answer_evidence WHERE id=?
                """, evidenceId);
        assertThat(row.get("independence")).isEqualTo("hinted");
        assertThat(row.get("independence_basis")).isEqualTo("tutoring_hint_before_submit");
        assertThat(row.get("independence_resolved")).isEqualTo(1);
        assertThat(row.get("hint_level")).as("必须记录实际提示层级").isEqualTo(2);
        assertThat(row.get("evidence_quality")).isEqualTo("hinted_wrong");
        assertThat(row.get("submission_id")).isNotNull();
        assertThat(row.get("initial_independence")).isEqualTo("unknown");
        assertThat(row.get("resolved_at")).isNotNull();

        Map<String, Object> m = matrix();
        assertThat(cell(m, "failedObserved")).as("应归入 failedObserved").isEqualTo(1);
        assertThat(cell(m, "failedUnknown")).isZero();
        assertThat(cell(m, "total")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // B1-2：教师辅导回复
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B1-2 教师回复：真实判题未通过 → 对账为 assisted → failedObserved")
    void teacherReplyThenFailed() {
        String requestId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO help_requests(id,offering_id,assignment_id,student_id,title,content,
                    student_attempt,workspace_revision,shared_tutoring_request_ids,issue_tags,status,created_at,updated_at)
                VALUES(?,?,?,?,'viewport 没生效','我加了 meta 但手机上还是缩放','写了一半',NULL,JSON_ARRAY(),JSON_ARRAY(),'open',
                    UTC_TIMESTAMP() - INTERVAL 3 HOUR, UTC_TIMESTAMP() - INTERVAL 3 HOUR)
                """, requestId, OFFERING, ASSIGNMENT, student);
jdbc.update("""
                INSERT INTO help_replies(id,help_request_id,offering_id,author_id,content,created_at)
                VALUES(?,?,?,?,'看 head 里 meta 的 content 是否完整',UTC_TIMESTAMP() - INTERVAL 2 HOUR)
                """, UUID.randomUUID().toString(), requestId, OFFERING, teacher);

        String checkId = runRealCheck(1);
        String evidenceId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);
        assertThat(jdbc.queryForObject("SELECT outcome FROM answer_evidence WHERE id=?", String.class, evidenceId))
                .isEqualTo("wrong");

        submit(1, Instant.now().plusSeconds(300));
        reconcileAll();

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT independence, independence_basis, independence_resolved, evidence_quality, submission_id
                FROM answer_evidence WHERE id=?
                """, evidenceId);
        assertThat(row.get("independence")).isEqualTo("assisted");
        assertThat(row.get("independence_basis")).isEqualTo("help_reply_before_submit");
        assertThat(row.get("independence_resolved")).isEqualTo(1);
        assertThat(row.get("evidence_quality")).isEqualTo("assisted_wrong");
        assertThat(row.get("submission_id")).isNotNull();

        Map<String, Object> m = matrix();
        assertThat(cell(m, "failedObserved")).isEqualTo(1);
        assertThat(cell(m, "total")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // B1-3：无有效判题结论
    // ------------------------------------------------------------------

    /**
     * <p><b>验证层级：领域结果夹具，不是真实容器故障测试。</b></p>
     *
     * <p>{@code outcomeOf} 判定 {@code not_applicable} 的条件是
     * {@code check.error != null} 或 {@code result.total <= 0}。真实容器正常执行时
     * 规则数恒大于 0，因此无法自然产生 {@code total = 0}；本用例直接构造该领域状态。</p>
     *
     * <p>另注意：{@code result} 为 {@code NULL} 的 check 会被 {@code recordOnce}
     * 直接跳过，**不产生任何证据**，所以不能用它来制造本场景。</p>
     *
     * <p>真实容器侧已由 {@code AnswerEvidenceChainIT}（真实执行）覆盖"判题成功"路径；
     * 本用例只覆盖 {@code invalid} 行的分类与矩阵归类。</p>
     */
    @Test
    @DisplayName("B1-3【领域夹具】result 非空且 total=0 → not_applicable / invalid 行（非真实容器故障产物）")
    void invalidExecutionBecomesNotApplicable() {
        // not_applicable 的真实条件（AnswerEvidenceService.outcomeOf）：result 非空且 total<=0；
        // 注意 result 为 NULL 的 check 会被 record() 直接跳过，不会产生证据。
        String checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,error,created_at,completed_at)
                VALUES(?,?,?,1,1,'course-check-v1','completed',JSON_OBJECT('passed',0,'total',0,'items',JSON_ARRAY()),NULL,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student);
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,1,1,'course-check-v1',?,?,REPEAT('e',64),2,UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, KP_510,
                "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"check\":\"exists\",\"selector\":\"meta\",\"expected\":null,\"property\":null,\"width\":390}]}");

        evidence.record(checkId);
        String evidenceId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT outcome, evidence_quality, independence, independence_resolved FROM answer_evidence WHERE id=?
                """, evidenceId);
        assertThat(row.get("outcome")).as("执行失败应归为无有效结论").isEqualTo("not_applicable");
        assertThat(row.get("evidence_quality")).isEqualTo("invalid_execution");

        Map<String, Object> m = matrix();
        assertThat(cell(m, "invalidUnknown")).as("先判题未提交 → invalid × unknown").isEqualTo(1);
        assertThat(cell(m, "failedUnknown")).as("不得被当成未通过").isZero();
        assertThat(cell(m, "passedUnknown")).isZero();
        assertThat(cell(m, "total")).isEqualTo(1);

        // 提交后对账：仍属 invalid 行，只是介入列变为 unobserved
        submit(1, Instant.now().plusSeconds(300));
        reconcileAll();
        Map<String, Object> after = matrix();
        assertThat(cell(after, "invalidUnobserved")).isEqualTo(1);
        assertThat(cell(after, "invalidUnknown")).isZero();
        assertThat(cell(after, "total")).isEqualTo(1);
    }
}
