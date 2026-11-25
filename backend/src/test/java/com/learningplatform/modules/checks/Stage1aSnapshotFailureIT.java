package com.learningplatform.modules.checks;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.analytics.AnswerEvidenceService;
import com.learningplatform.modules.analytics.AnswerEvidenceStore;
import com.learningplatform.modules.analytics.EvidenceBackfillWorker;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T5-C2：快照写入失败的 B+D 修复验证（真实 MySQL + 真实事务）。
 *
 * <p>故障注入方式：**不 Mock、不破坏生产数据**。</p>
 * <ul>
 *   <li>"快照 SQL 失败但库可访问"：预先插入同主键的 {@code check_rule_snapshot} 行，
 *       让真实 INSERT 撞主键 —— 真实的数据库级失败，且事务仍然存活。</li>
 *   <li>"失败标记也写不进去"：把 {@link CheckRuleSnapshotStore} 指向一个不可达的数据源，
 *       它与判题行使用**不同的** JdbcTemplate，因此不影响判题行的回滚验证。</li>
 * </ul>
 */
@Testcontainers
class Stage1aSnapshotFailureIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_snapshot_failure")
            .withUsername("sf_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static AnswerEvidenceStore store;
    private static JdbcTransactionManager txManager;
    private static JsonMapper json;

    private String student;
    private CheckStore.Policy policy;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        store = new AnswerEvidenceStore(jdbc, JsonMapper.builder().build());
        txManager = new JdbcTransactionManager(ds);
        json = JsonMapper.builder().build();
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        student = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'快照学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, student, "sf." + student.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, student);
        // assignment_checks 依赖 (assignment_id, student_id) 存在工作区
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, student);
        var rule = new java.util.LinkedHashMap<String, Object>();
        rule.put("id", "viewport"); rule.put("check", "exists"); rule.put("title", "移动端 viewport");
        rule.put("selector", "meta[name=viewport]"); rule.put("expected", "");
        rule.put("property", ""); rule.put("width", 390);
        var config = new java.util.LinkedHashMap<String, Object>();
        config.put("kind", "web_lab"); config.put("rules", List.of(rule));
        policy = new CheckStore.Policy(1, config);
    }

    private CheckRuleSnapshotStore healthyStore() {
        return new CheckRuleSnapshotStore(jdbc, json, Clock.fixed(NOW, ZoneOffset.UTC), true);
    }

    private CheckRuleSnapshotStore brokenStore() {
        var dead = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:1/nowhere?connectTimeout=500", "u", "p"));
        return new CheckRuleSnapshotStore(dead, json, Clock.fixed(NOW, ZoneOffset.UTC), true);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private Map<String, Object> marker(String checkId) {
        return jdbc.queryForMap("SELECT * FROM evidence_task_failure WHERE task_key=?", "snapshot:" + checkId);
    }

    // ------------------------------------------------------------------
    // 正常路径
    // ------------------------------------------------------------------

    @Test
    @DisplayName("正常：快照写入成功，不产生任何失败标记")
    void normalSnapshotIsWritten() {
        String checkId = UUID.randomUUID().toString();
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);

        assertThat(count("SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", checkId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure")).isZero();
    }

    // ------------------------------------------------------------------
    // 场景 A：快照 SQL 失败，数据库仍可访问
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A：快照写在真实库上失败（主键冲突）→ 落 snapshot 标记且 quarantined=1")
    void snapshotFailureMarksAndQuarantines() {
        String checkId = UUID.randomUUID().toString();
        // 先正常写一份，占住主键
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);
        assertThat(count("SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", checkId)).isEqualTo(1);

        // 再次写入同 checkId → 真实 DuplicateKeyException → 走标记路径（不抛出）
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);

        Map<String, Object> row = marker(checkId);
        assertThat(row.get("task_kind")).isEqualTo("snapshot");
        assertThat(row.get("quarantined")).isEqualTo(1);
        assertThat(String.valueOf(row.get("last_error_code"))).contains("DuplicateKey");
        // 快照仍只有一份，未被破坏
        assertThat(count("SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", checkId)).isEqualTo(1);
        // 不伪造任何学习证据
        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).isZero();
    }

    @Test
    @DisplayName("A2：重复触发不产生重复标记（task_key 幂等）")
    void repeatedTriggerDoesNotDuplicateMarker() {
        String checkId = UUID.randomUUID().toString();
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);
        healthyStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);

        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure WHERE task_key=?", "snapshot:" + checkId))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 场景 B：失败标记也写不进去 → 整个事务回滚
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B：快照与标记均写不进去时抛出，外层事务整体回滚（不留半截数据）")
    void markerFailureRollsBackWholeTransaction() {
        String checkId = UUID.randomUUID().toString();
        var tx = new TransactionTemplate(txManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            // 判题行先写入（真实插入，位于事务内）
            jdbc.update("""
                    INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                        checker_version,status,created_at)
                    VALUES(?,?,?,1,1,'course-check-v1','queued',UTC_TIMESTAMP())
                    """, checkId, ASSIGNMENT, student);
            // 快照写失败 → 标记也写失败 → 抛 IllegalStateException
            brokenStore().record(checkId, ASSIGNMENT, student, 1, policy, "course-check-v1", KP_510);
        })).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("拒绝提交判题任务");

        // 关键断言：判题行必须随事务回滚，不能留下"有判题、无快照、无标记"的残缺
        assertThat(count("SELECT COUNT(*) FROM assignment_checks WHERE id=?", checkId))
                .as("整个 create 事务必须回滚").isZero();
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure")).isZero();
    }

    // ------------------------------------------------------------------
    // 补偿任务识别与隔离
    // ------------------------------------------------------------------

    @Test
    @DisplayName("补偿任务不重试快照失败记录、不产证据，且可统计缺失数量")
    void backfillSkipsSnapshotFailedChecks() {
        // 造一条"已完成判题 + 无快照"的记录，并写入 snapshot 失败标记
        String checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,created_at,completed_at)
                VALUES(?,?,?,1,1,'course-check-v1','completed',
                    JSON_OBJECT('passed',3,'total',3,'items',JSON_ARRAY()),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student);
        jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,last_error_at,next_attempt_at,
                    last_error_code,quarantined,created_at,updated_at)
                VALUES(?, 'snapshot', 1, UTC_TIMESTAMP(), UTC_TIMESTAMP(), 'DataIntegrityViolation', 1,
                    UTC_TIMESTAMP(), UTC_TIMESTAMP())
                """, "snapshot:" + checkId);

        var worker = new EvidenceBackfillWorker(store,
                new AnswerEvidenceService(store, null, Clock.fixed(NOW, ZoneOffset.UTC), txManager, true, 30, 8),
                Clock.fixed(Instant.now().plusSeconds(3600), ZoneOffset.UTC), true, true, true, 200);

        worker.backfill();
        worker.backfill();

        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).as("不得伪造证据").isZero();
        assertThat(store.snapshotMissingCount()).as("可统计").isEqualTo(1);
        assertThat(worker.snapshotMissing()).isEqualTo(1);
        // 既有 write / resolve 记录不受影响
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure WHERE task_kind='snapshot'")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 原有语义不回归
    // ------------------------------------------------------------------

    @Test
    @DisplayName("V24 后 write / resolve 两类记录仍可正常写入")
    void existingKindsStillAllowed() {
        jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('write:abc','write',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """);
        jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('resolve:abc','resolve',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """);
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure WHERE task_kind IN ('write','resolve')"))
                .isEqualTo(2);
        // 非法 kind 仍被拒绝
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('bogus:abc','bogus',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """))
                .hasMessageContaining("ck_evidence_task_kind");
    }
}
