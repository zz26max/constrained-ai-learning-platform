package com.learningplatform.modules.analytics;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.auth.dto.UserDTO;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T2 可靠性 + T3 权限边界（真实 Spring 上下文 + 真实 MySQL）。
 *
 * <p>与 {@code AnswerEvidenceChainIT} 的分工：那个用真实判题容器验证**生产链路**；
 * 这里验证**可靠性行为与读取隔离**。为构造边界条件，本类会直接写
 * {@code assignment_checks} 夹具——但证据本身仍由服务写入，不手写证据行。</p>
 */
@SpringBootTest(properties = {
        "analytics.check-evidence-enabled=true",
        "analytics.evidence-backfill-enabled=true",
        "analytics.evidence-reconcile-enabled=true",
        "analytics.evidence-max-attempts=3",
        "checks.enabled=false",
        "AI_WORKER_ENABLED=false"
})
@Testcontainers
class AnswerEvidenceReliabilityIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP = "00000000-0000-4000-8000-000000000510";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("answer_evidence_reliability")
            .withUsername("rel_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired AnswerEvidenceStore store;
    @Autowired AnswerEvidenceService evidence;
    @Autowired EvidenceBackfillWorker worker;
    @Autowired MyKnowledgeEvidenceService myEvidence;
    @Autowired com.learningplatform.modules.analytics.service.LearningEventService events;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;

    private String studentA;
    private String studentB;

    @BeforeEach
    void seedTwoStudents() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM workspaces WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM learning_events WHERE type='check_completed'");
        studentA = seedStudent("rel.a");
        studentB = seedStudent("rel.b");
    }

    private String seedStudent(String username) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'可靠性学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, username + "." + id.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, id);
        // assignment_checks 的外键要求 (assignment_id, student_id) 存在对应工作区
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, id);
        return id;
    }

    private static UserDTO user(String id, String... roles) {
        return new UserDTO(id, "u-" + id.substring(0, 8), "学生", List.of(roles));
    }

    // ------------------------------------------------------------------
    // T2 可靠性
    // ------------------------------------------------------------------

    @Test
    @DisplayName("失败按指数退避、达到阈值隔离、可人工重置；成功后自动结算")
    void failureBackoffQuarantineAndReset() {
        String key = "write:" + UUID.randomUUID();
        Instant now = clock.instant();

        store.recordFailure(key, "write", "X", now, 3);
        var first = store.findFailure(key).orElseThrow();
        assertThat(first.attempts()).isEqualTo(1);
        assertThat(first.quarantined()).isZero();
        assertThat(first.nextAttemptAt()).isAfter(now);

        store.recordFailure(key, "write", "X", now, 3);
        var second = store.findFailure(key).orElseThrow();
        assertThat(second.attempts()).isEqualTo(2);
        assertThat(second.nextAttemptAt())
                .as("退避时间必须随失败次数增长")
                .isAfter(first.nextAttemptAt());

        store.recordFailure(key, "write", "X", now, 3);
        var third = store.findFailure(key).orElseThrow();
        assertThat(third.attempts()).isEqualTo(3);
        assertThat(third.quarantined()).as("达到阈值必须隔离").isEqualTo(1);
        assertThat(store.quarantinedCount()).isEqualTo(1);

        assertThat(store.resetFailure(key, now)).isEqualTo(1);
        var reset = store.findFailure(key).orElseThrow();
        assertThat(reset.attempts()).isZero();
        assertThat(reset.quarantined()).isZero();

        store.clearFailure(key);
        assertThat(store.findFailure(key)).isEmpty();
    }

    @Test
    @DisplayName("被隔离的任务不再进入扫描批次，未隔离的仍被处理")
    void quarantinedTasksLeaveTheScanBatch() {
        String checkId = seedCompletedCheck(studentA);
        store.recordFailure("write:" + checkId, "write", "X", clock.instant(), 1);
        assertThat(store.findFailure("write:" + checkId).orElseThrow().quarantined()).isEqualTo(1);

        assertThat(store.backfillCandidates(clock.instant(), 200)).doesNotContain(checkId);

        store.resetFailure("write:" + checkId, clock.instant());
        assertThat(store.backfillCandidates(clock.instant(), 200)).contains(checkId);
    }

    @Test
    @DisplayName("判题重放不产生重复证据（幂等）")
    void replayDoesNotDuplicateEvidence() {
        String checkId = seedCompletedCheck(studentA);

        evidence.record(checkId);
        evidence.record(checkId);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", Integer.class, checkId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", Integer.class, checkId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("无快照或无主知识点时跳过，且不记失败状态")
    void missingSnapshotOrPrimaryIsSkippedWithoutFailure() {
        // 有 check 行但没有快照
        String noSnapshot = seedCheckRowOnly(studentA, "00000000-0000-4000-8000-0000000006c1");
        evidence.record(noSnapshot);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", Integer.class, noSnapshot))
                .isZero();
        assertThat(store.findFailure("write:" + noSnapshot)).isEmpty();

        // 有快照但主知识点为 NULL
        String noPrimary = seedCompletedCheck(studentA, 2);
        jdbc.update("UPDATE check_rule_snapshot SET primary_knowledge_point_id=NULL WHERE assignment_check_id=?",
                noPrimary);
        evidence.record(noPrimary);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE assignment_check_id=?", Integer.class, noPrimary))
                .isZero();
        assertThat(store.findFailure("write:" + noPrimary)).isEmpty();
    }

    @Test
    @DisplayName("checker 类型学习事件真实落库且幂等")
    void checkerEventIsPersisted() {
        String assignmentId = ASSIGNMENT;
        String key = "check:" + UUID.randomUUID();
        events.checker(studentA, OFFERING, assignmentId, "check_completed", key, clock.instant());
        events.checker(studentA, OFFERING, assignmentId, "check_completed", key, clock.instant());

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM learning_events WHERE source='checker' AND type='check_completed'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT source_event_key FROM learning_events WHERE source='checker'", String.class))
                .isEqualTo(key);
    }

    // ------------------------------------------------------------------
    // T3 权限与边界
    // ------------------------------------------------------------------

    @Test
    @DisplayName("双账号隔离：A 只见 A，B 只见 B")
    void twoStudentsAreIsolated() {
        evidence.record(seedCompletedCheck(studentA));
        evidence.record(seedCompletedCheck(studentB));

        Map<String, Object> a = myEvidence.list(user(studentA, "student"), null, 1, 20);
        Map<String, Object> b = myEvidence.list(user(studentB, "student"), null, 1, 20);

        assertThat((Integer) a.get("total")).isEqualTo(1);
        assertThat((Integer) b.get("total")).isEqualTo(1);
        assertThat(a.get("items").toString()).doesNotContain(studentB);
        assertThat(b.get("items").toString()).doesNotContain(studentA);
        // 响应体本身不含 studentId
        assertThat(a.get("items").toString()).doesNotContain("studentId");
    }

    @Test
    @DisplayName("按知识点过滤、空数据与分页边界正常")
    void filterAndEmptyState() {
        evidence.record(seedCompletedCheck(studentA));

        assertThat((Integer) myEvidence.list(user(studentA, "student"), KP, 1, 20).get("total")).isEqualTo(1);
        assertThat((Integer) myEvidence.list(user(studentA, "student"),
                "00000000-0000-4000-8000-000000000511", 1, 20).get("total")).isZero();
        assertThat((Integer) myEvidence.list(user(studentB, "student"), null, 1, 20).get("total")).isZero();

        Map<String, Object> empty = myEvidence.list(user(studentB, "student"), null, 1, 20);
        assertThat((List<?>) empty.get("items")).isEmpty();
        assertThat(empty.get("summary")).isNotNull();
    }

    @Test
    @DisplayName("非学生角色不能读取学生证据接口")
    void nonStudentIsRejected() {
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                myEvidence.list(user(studentA, "teacher"), null, 1, 20)))
                .as("教师不能通过学生接口读取")
                .isNotNull();
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                myEvidence.list(user(studentA, "admin"), null, 1, 20)))
                .as("管理员不能通过学生接口读取")
                .isNotNull();
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    /** 插入一条已完成判题 + 快照（主知识点已冻结），供服务写证据。 */
    private String seedCompletedCheck(String studentId) {
        return seedCompletedCheck(studentId, 1);
    }

    private String seedCompletedCheck(String studentId, int revision) {
        String checkId = seedCheckRowOnly(studentId, UUID.randomUUID().toString(), revision);
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,1,'course-check-v1',?,?,REPEAT('a',64),3,UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, studentId, revision, KP,
                "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"check\":\"exists\",\"selector\":\"meta\",\"expected\":null,\"property\":null,\"width\":390}]}");
        return checkId;
    }

    private String seedCheckRowOnly(String studentId, String checkId) {
        return seedCheckRowOnly(studentId, checkId, 1);
    }

    private String seedCheckRowOnly(String studentId, String checkId, int revision) {
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,created_at,completed_at)
                VALUES(?,?,?,?,1,'course-check-v1','completed',
                    JSON_OBJECT('passed',3,'total',3,'items',JSON_ARRAY()),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, studentId, revision);
        return checkId;
    }
}
