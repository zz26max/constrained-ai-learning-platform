package com.learningplatform.modules.checks;

import com.learningplatform.modules.analytics.AnswerEvidenceService;
import com.learningplatform.modules.analytics.AnswerEvidenceStore;
import com.learningplatform.modules.analytics.EvidenceBackfillWorker;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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

import com.learningplatform.modules.checks.CheckRunner;
import com.learningplatform.modules.checks.CheckStore;
import com.learningplatform.modules.checks.CheckWorker;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 阶段 1a 功能开关的**行为级**验证（T5-A2 的 B / D1 / D2 / D3）。
 *
 * <p>不靠读配置或字段名宣布通过：每个场景都在真实 MySQL 上跑真实服务/真实判题容器，
 * 再用数据库与矩阵断言结果。开关通过构造函数显式传入，等价于 Spring 的
 * {@code @Value} 注入结果（绑定关系另由 {@code /api/v1/me/config} 运行时实验证明）。</p>
 */
@Testcontainers
class Stage1aSwitchBehaviourIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final String AI_POLICY = "00000000-0000-4000-8000-000000000710";
    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    private static final String EV_COLS = """
            id,student_id,offering_id,assignment_id,knowledge_point_id,submission_id,assignment_check_id,\
            workspace_revision,policy_version,checker_version,rule_set_hash,total_rules,failed_rules,\
            failed_rule_ids,outcome,error_class,independence,initial_independence,independence_basis,\
            independence_resolved,resolved_at,hint_level,evidence_quality,is_current,occurred_at""";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_switches")
            .withUsername("sw_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static AnswerEvidenceStore store;
    private static JsonMapper json;
    private static JdbcTransactionManager txManager;

    private String student;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        json = JsonMapper.builder().build();
        store = new AnswerEvidenceStore(jdbc, json);
        txManager = new JdbcTransactionManager(ds);
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM submissions WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM workspaces WHERE assignment_id=?", ASSIGNMENT);
        student = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'开关学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, student, "sw." + student.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, student);
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, student);
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private AnswerEvidenceService evidence(boolean master) {
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return new AnswerEvidenceService(store, null, clock, txManager, master, 30, 8);
    }

    private EvidenceBackfillWorker worker(boolean master, boolean backfill, boolean reconcile) {
        var clock = Clock.fixed(Instant.now().plusSeconds(3600), ZoneOffset.UTC);
        return new EvidenceBackfillWorker(store, evidence(master), clock, master, backfill, reconcile, 200);
    }

    /** 一条已完成、带快照、但尚无证据的判题（补偿候选）。 */
    private String completedCheckWithoutEvidence(int revision) {
        String checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,created_at,completed_at)
                VALUES(?,?,?,?,1,'course-check-v1','completed',
                    JSON_OBJECT('passed',3,'total',3,'items',JSON_ARRAY()),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, revision);
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,1,'course-check-v1',?,?,REPEAT('a',64),3,UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, revision, KP_510,
                "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"check\":\"exists\",\"selector\":\"meta\",\"expected\":null,\"property\":null,\"width\":390}]}");
        return checkId;
    }

    /** 一条临时态证据（对账候选）。 */
    private String provisionalEvidence(int revision) {
        String checkId = completedCheckWithoutEvidence(revision);
        evidence(true).record(checkId);
        return jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, checkId);
    }

    private void submit(int revision) {
        // 用显式工作区 ID + INSERT ... VALUES：INSERT ... SELECT 命中 0 行会静默插入 0 条，曾导致夹具假成功。
        String workspaceId = jdbc.query("SELECT id FROM workspaces WHERE assignment_id=? AND student_id=?",
                (rs, n) -> rs.getString(1), ASSIGNMENT, student).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("夹具缺少工作区：" + ASSIGNMENT));
        jdbc.update("""
                INSERT INTO submissions(id,offering_id,assignment_id,workspace_id,student_id,attempt_no,
                    workspace_revision,reflection,content_version,assignment_title_snapshot,max_score_snapshot,
                    ai_policy_id,due_at_snapshot,submitted_at,is_late,is_current,created_at)
                VALUES(?,?,?,?,?,1,?,'x',1,'A',100.00,?,'2027-06-30 00:00:00',?,0,1,?)
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, workspaceId, student, revision,
                AI_POLICY, java.sql.Timestamp.from(NOW.plusSeconds(60)),
                java.sql.Timestamp.from(NOW.plusSeconds(60)));
    }

    private int evidenceCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM answer_evidence", Integer.class);
    }

    private int resolvedCount() {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(independence_resolved),0) FROM answer_evidence", Integer.class);
    }

    /** 矩阵值来自 COALESCE(SUM(...),0)，JDBC 返回 BigDecimal，统一按 int 比较。 */
    private static int cell(Map<String, Object> matrix, String key) {
        Object v = matrix.get(key);
        assertThat(v).as("矩阵字段 %s 不得为 null", key).isNotNull();
        return ((Number) v).intValue();
    }
    @SuppressWarnings("unchecked")
    private Map<String, Object> matrix() {
        return (Map<String, Object>) store.summaryForStudent(student, null).get("matrix");
    }

    // ------------------------------------------------------------------
    // B：CHECKS_ENABLED=true + 证据总闸=false
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B：判题真实执行，但不产生新证据，也不改动已有证据")
    void judgingRunsButEvidenceStaysOffWhenMasterSwitchClosed() {
        // 先造一条已有证据作为"不得被改动"的基线
        String existingCheck = completedCheckWithoutEvidence(1);
        evidence(true).record(existingCheck);
        String existingId = jdbc.queryForObject(
                "SELECT id FROM answer_evidence WHERE assignment_check_id=?", String.class, existingCheck);
        String beforeRow = jdbc.queryForObject(
                "SELECT CONCAT_WS('|',outcome,independence,independence_resolved,evidence_quality) FROM answer_evidence WHERE id=?",
                String.class, existingId);

        // 再发起一次真实判题（真实容器），证据总闸关闭
        String checkId = UUID.randomUUID().toString();
        var rule = new java.util.LinkedHashMap<String, Object>();
        rule.put("id", "viewport");
        rule.put("check", "exists");
        rule.put("title", "移动端 viewport");
        rule.put("selector", "meta[name=viewport]");
        rule.put("expected", "");
        rule.put("property", "");
        rule.put("width", 390);
        var config = new java.util.LinkedHashMap<String, Object>();
        config.put("kind", "web_lab");
        config.put("rules", java.util.List.of(rule));
        var policy = new CheckStore.Policy(1, config);
        var files = new java.util.HashMap<String, String>();
        jdbc.query("SELECT file_path,content FROM assignment_initial_files WHERE assignment_id=?",
                rs -> { files.put(rs.getString(1), rs.getString(2)); }, ASSIGNMENT);
        var checks = new CheckStore(jdbc, json);
        checks.enqueue(checkId, ASSIGNMENT, student, 5, policy, files, NOW);
        var workerForCheck = new CheckWorker(checks,
                new CheckRunner(json, "lms-web-check:1", "lms-sql-check:1"),
                Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC), true, evidence(false));
        workerForCheck.execute(checkId);

        // 1) 判题确实执行并产生结果
        assertThat(jdbc.queryForObject("SELECT status FROM assignment_checks WHERE id=?", String.class, checkId))
                .as("判题必须真实执行").isEqualTo("completed");
        assertThat(jdbc.queryForObject("SELECT result IS NOT NULL FROM assignment_checks WHERE id=?", Boolean.class, checkId))
                .isTrue();

        // 2) 不产生新证据
        assertThat(evidenceCount()).as("总闸关闭时不得新增证据").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", Integer.class, checkId))
                .isZero();

        // 3) 快照仍按设计写入（快照受证据总闸控制，这里验证"关闭时不写"）
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", Integer.class, checkId))
                .as("快照由 CheckRuleSnapshotStore 独立控制；本用例未启用它，故不写")
                .isZero();

        // 4) 已有证据一字未改
        String afterRow = jdbc.queryForObject(
                "SELECT CONCAT_WS('|',outcome,independence,independence_resolved,evidence_quality) FROM answer_evidence WHERE id=?",
                String.class, existingId);
        assertThat(afterRow).isEqualTo(beforeRow);
    }

    // ------------------------------------------------------------------
    // D1：补偿子开关
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D1：关闭 BACKFILL 不补偿，开启后补偿且不产生重复")
    void backfillSwitchControlsCompensation() {
        completedCheckWithoutEvidence(1);
        assertThat(evidenceCount()).isZero();

        var off = worker(true, false, true);
        off.scan();
        assertThat(evidenceCount()).as("关闭 BACKFILL 时不恢复").isZero();

        var on = worker(true, true, true);
        on.scan();
        assertThat(evidenceCount()).as("开启 BACKFILL 后恢复").isEqualTo(1);

        on.scan();
        assertThat(evidenceCount()).as("重复补偿不得产生重复证据").isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // D2：对账子开关
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D2：关闭 RECONCILE 保持待核对，开启后七字段补齐且矩阵重归类")
    void reconcileSwitchControlsReconciliation() {
        provisionalEvidence(1);
        submit(1);
        assertThat(resolvedCount()).isZero();
        assertThat(cell(matrix(), "passedUnknown")).as("待核对证据落在 passedUnknown").isEqualTo(1);

        worker(true, true, false).scan();
        assertThat(resolvedCount()).as("关闭 RECONCILE 时保持待核对").isZero();
        assertThat(cell(matrix(), "passedUnknown")).as("待核对证据落在 passedUnknown").isEqualTo(1);

        worker(true, true, true).scan();
        assertThat(resolvedCount()).isEqualTo(1);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT independence, independence_basis, independence_resolved, resolved_at, hint_level,
                       evidence_quality, submission_id, initial_independence
                FROM answer_evidence
                """);
        assertThat(row.get("independence")).isEqualTo("unassisted");
        assertThat(row.get("independence_basis")).as("依据必须精确为未提交时政策已启用").isEqualTo("no_hint_policy_enabled_at_submit");
        assertThat(row.get("independence_resolved")).isEqualTo(1);
        assertThat(row.get("resolved_at")).as("对账必须写入 resolved_at").isNotNull();
        assertThat(row.get("hint_level")).isEqualTo(0);
        assertThat(row.get("evidence_quality")).isEqualTo("valid_unassisted");
        String expectedSubmission = jdbc.queryForObject(
                "SELECT id FROM submissions WHERE assignment_id=? AND student_id=? AND workspace_revision=1",
                String.class, ASSIGNMENT, student);
        assertThat(row.get("submission_id")).as("必须精确指向该 revision 的提交").isEqualTo(expectedSubmission);
        assertThat(row.get("initial_independence")).as("首次值必须保留").isEqualTo("unknown");

        Map<String, Object> m = matrix();
        assertThat(cell(m, "passedUnknown")).isEqualTo(0);
        assertThat(cell(m, "passedUnobserved")).isEqualTo(1);
        assertThat(cell(m, "total")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // D3：总闸从属
    // ------------------------------------------------------------------

    @Test
    @DisplayName("D3：总闸关闭时，补偿与对账子开关不得单独生效")
    void subSwitchesCannotBypassMasterSwitch() {
        // 补偿候选 + 对账候选各一条
        completedCheckWithoutEvidence(1);
        provisionalEvidence(3);
        submit(3);
        int before = evidenceCount();
        assertThat(before).isEqualTo(1);

        var worker = worker(false, true, true);
        worker.scan();
        assertThat(evidenceCount()).as("子开关开启但总闸关闭时不得补偿写入").isEqualTo(before);

        worker.scan();
        assertThat(resolvedCount()).as("子开关开启但总闸关闭时不得对账").isZero();

        // 已有证据仍可查询（读取不受总闸影响）
        assertThat(store.listForStudent(student, null, 0, 50)).hasSize(before);
        assertThat(store.summaryForStudent(student, null)).containsKey("matrix");
    }

    // ------------------------------------------------------------------
    // 双账号隔离（顺带覆盖，成本低）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("双账号：矩阵与列表互不可见")
    void twoStudentsAreIsolated() {
        evidence(true).record(completedCheckWithoutEvidence(1));
        String other = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'开关学生B','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, other, "sw.b." + other.substring(0, 8));

        assertThat(((Number) matrix().get("total")).intValue()).isEqualTo(1);
        Map<String, Object> otherMatrix = store.summaryForStudent(other, null) == null ? Map.of()
                : (Map<String, Object>) ((Map<String, Object>) store.summaryForStudent(other, null)).get("matrix");
        assertThat(((Number) otherMatrix.get("total")).intValue()).isZero();
        assertThat(store.listForStudent(other, null, 0, 50)).isEmpty();
    }
}
