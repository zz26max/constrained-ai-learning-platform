package com.learningplatform.modules.checks;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T5-B2：并发证据一致性、唯一键竞争与快照写入失败。
 *
 * <p>并发用**真实线程 + 真实独立事务**（每个 {@code record} 自带
 * {@code TransactionTemplate}），用 {@link CountDownLatch} 保证同时起跑，
 * 而不是把同一次调用串行执行两遍。</p>
 */
@Testcontainers
class Stage1aConcurrencyIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final Instant NOW = Instant.parse("2026-11-23T00:00:00Z");

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_concurrency")
            .withUsername("cc_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static AnswerEvidenceStore store;
    private static JdbcTransactionManager txManager;

    private String student;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        jdbc = new JdbcTemplate(ds);
        store = new AnswerEvidenceStore(jdbc, JsonMapper.builder().build());
        txManager = new JdbcTransactionManager(ds);
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM workspaces WHERE assignment_id=?", ASSIGNMENT);
        student = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'并发学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, student, "cc." + student.substring(0, 8));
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
    // 夹具
    // ------------------------------------------------------------------

    private AnswerEvidenceService service() {
        return new AnswerEvidenceService(store, null, Clock.fixed(NOW, ZoneOffset.UTC), txManager, true, 30, 8);
    }

    private String seedCheck(int revision, int policyVersion) {
        String checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,created_at,completed_at)
                VALUES(?,?,?,?,?,'course-check-v1','completed',
                    JSON_OBJECT('passed',3,'total',3,'items',JSON_ARRAY()),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, revision, policyVersion);
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,?,'course-check-v1',?,?,REPEAT('c',64),3,UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, revision, policyVersion, KP_510,
                "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"check\":\"exists\",\"selector\":\"meta\",\"expected\":null,\"property\":null,\"width\":390}]}");
        return checkId;
    }

    /** 并发执行 task N 次，同时起跑，返回捕获到的异常。 */
    private List<Throwable> runConcurrently(int threads, RunnableWithCheck task) throws Exception {
        var errors = java.util.Collections.synchronizedList(new ArrayList<Throwable>());
        var ready = new CountDownLatch(threads);
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        task.run();
                    } catch (Throwable t) {
                        errors.add(t);
                    }
                });
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();   // 同时放行
            pool.shutdown();
            assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }
        return errors;
    }

    private interface RunnableWithCheck {
        void run() throws Exception;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> matrix() {
        return (Map<String, Object>) store.summaryForStudent(student, null).get("matrix");
    }

    private static int cell(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).intValue();
    }

    // ------------------------------------------------------------------
    // 场景 A：同源任务重复执行（并发）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("A：8 线程并发处理同一条判题 → 仅 1 条证据、仅 1 条 current、矩阵不重复")
    void sameCheckConcurrentlyRecordedOnce() throws Exception {
        String checkId = seedCheck(1, 1);
        var svc = service();
        var successes = new AtomicInteger();

        List<Throwable> errors = runConcurrently(8, () -> {
            svc.record(checkId);
            successes.incrementAndGet();
        });

        assertThat(errors).as("并发重复执行不得向外抛异常").isEmpty();
        assertThat(successes.get()).isEqualTo(8);
        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).as("同源只允许一条证据").isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM answer_evidence WHERE is_current=1")).isEqualTo(1);
        assertThat(cell(matrix(), "total")).isEqualTo(1);
        assertThat(cell(matrix(), "passedUnknown")).isEqualTo(1);
    }

    @Test
    @DisplayName("A2：唯一键真的会拦重复来源（直接双写 → DuplicateKeyException）")
    void uniqueKeyRejectsDuplicateSource() {
        String checkId = seedCheck(1, 1);
        service().record(checkId);
        var row = jdbc.queryForMap("SELECT * FROM answer_evidence");

        // 绕过服务层直接再插一条同 (check, kp) → 必须被 uq_answer_evidence_source 拒绝
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO answer_evidence(id,student_id,offering_id,assignment_id,knowledge_point_id,
                    submission_id,assignment_check_id,workspace_revision,policy_version,checker_version,
                    rule_set_hash,total_rules,failed_rules,failed_rule_ids,outcome,error_class,
                    independence,initial_independence,independence_basis,independence_resolved,resolved_at,
                    hint_level,evidence_quality,is_current,occurred_at)
                VALUES(?,?,?,?,?,NULL,?,?,?,'course-check-v1',REPEAT('c',64),3,0,JSON_ARRAY(),
                    'correct',NULL,'unknown',NULL,'no_submission_pending',0,NULL,NULL,'unknown_independence',0,UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), student, OFFERING, ASSIGNMENT, KP_510,
                checkId, row.get("workspace_revision"), row.get("policy_version")))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 场景 B：新旧 revision 并发完成
    // ------------------------------------------------------------------

    @Test
    @DisplayName("B：新 revision 先完成、旧 revision 后写入 → 新 rev 保持 current，旧 rev 不覆盖")
    void olderRevisionNeverStealsCurrent() throws Exception {
        String rev3 = seedCheck(3, 1);
        String rev2 = seedCheck(2, 1);
        var svc = service();

        // 两个线程同时起跑；写入顺序由版本比较决定，不由完成顺序决定
        var latch = new CountDownLatch(1);
        var t1 = new Thread(() -> { try { latch.await(); } catch (InterruptedException ignored) { } svc.record(rev3); });
        var t2 = new Thread(() -> { try { latch.await(); } catch (InterruptedException ignored) { } svc.record(rev2); });
        t1.start();
        t2.start();
        Thread.sleep(200);
        latch.countDown();
        t1.join(30_000);
        t2.join(30_000);

        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).as("两个 revision 各一条历史").isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT workspace_revision FROM answer_evidence WHERE is_current=1", Integer.class))
                .as("current 必须是 revision 3").isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM answer_evidence WHERE workspace_revision=2 AND is_current=0"))
                .as("旧 revision 必须保留为非 current").isEqualTo(1);
        assertThat(cell(matrix(), "total")).as("矩阵只统计 current").isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 场景 C：同 revision、不同 policy_version
    // ------------------------------------------------------------------

    @Test
    @DisplayName("C：同 revision 的不同政策版本允许各自判题，current 取 policy_version 较大者")
    void sameRevisionDifferentPolicyVersions() {
        // 数据库唯一键 uk_check_policy_revision = (assignment, student, revision, policy_version)
        String pv1 = seedCheck(1, 1);
        String pv2 = seedCheck(1, 2);
        var svc = service();

        svc.record(pv2);   // 先写较新政策
        svc.record(pv1);   // 再写较旧政策，不得抢占 current

        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT policy_version FROM answer_evidence WHERE is_current=1", Integer.class))
                .as("current 取 policy_version 较大者").isEqualTo(2);
        assertThat(cell(matrix(), "total")).isEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 快照写入失败
    // ------------------------------------------------------------------

    @Test
    @DisplayName("快照写入失败：判题不受影响，但不产生证据（仅 WARN，无持久告警）")
    void snapshotFailureSkipsEvidenceButKeepsCheck() {
        String checkId = seedCheck(1, 1);
        jdbc.update("DELETE FROM check_rule_snapshot WHERE assignment_check_id=?", checkId);

        // 模拟快照丢失：证据生产找不到快照 → 跳过，且不记失败状态
        service().record(checkId);

        assertThat(count("SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", checkId))
                .as("无快照不产证据").isZero();
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure")).as("跳过不算失败").isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM assignment_checks WHERE id=?", String.class, checkId))
                .as("判题记录本身完好").isEqualTo("completed");
    }

    @Test
    @DisplayName("C2 契约：快照与失败标记都写不进去时，CheckRuleSnapshotStore 必须抛出（不再吞异常）")
    void snapshotStoreFailurePropagates() {
        var broken = new org.springframework.jdbc.core.JdbcTemplate(
                new DriverManagerDataSource("jdbc:mysql://127.0.0.1:1/none", "u", "p"));
        var snapshots = new CheckRuleSnapshotStore(broken, JsonMapper.builder().build(),
                Clock.fixed(NOW, ZoneOffset.UTC), true);
        var rule = new java.util.LinkedHashMap<String, Object>();
        rule.put("id", "viewport"); rule.put("check", "exists"); rule.put("selector", "meta");
        rule.put("expected", ""); rule.put("property", ""); rule.put("width", 390);
        var config = new java.util.LinkedHashMap<String, Object>();
        config.put("kind", "web_lab"); config.put("rules", List.of(rule));

        // C2 起：快照写失败后若失败标记也写不进（本例使用不可达数据源），必须抛出，
        // 让外层 CheckService.create 事务整体回滚，绝不留"有判题、无快照、无标记"的残缺。
        assertThatThrownBy(() -> snapshots.record(UUID.randomUUID().toString(), ASSIGNMENT, student, 1,
                new CheckStore.Policy(1, config), "course-check-v1", KP_510))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("拒绝提交判题任务");
    }
}
