package com.learningplatform.modules.analytics;

import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V21–V23 的迁移与约束验收（T1）。
 *
 * <p>在 Testcontainers 的**全新空库**上跑 V1–V23，验证：</p>
 * <ul>
 *   <li>三个新对象被创建：{@code assignment_knowledge_points.is_primary}、
 *       {@code check_rule_snapshot}、{@code answer_evidence}、{@code evidence_task_failure}</li>
 *   <li>V21 的试点回填结果正确（…510 为 …610/…612 的主知识点，…511 显式标 0）</li>
 *   <li>关键 CHECK 真的拒绝非法数据（不是写在文档里的装饰）</li>
 *   <li>两个唯一键真的防重（同一 check 同一知识点、同一学生同作业同知识点仅一条 current）</li>
 * </ul>
 *
 * <p>不需要 Spring 上下文，也不需要本地开发库——只连临时容器。</p>
 */
@Testcontainers
class AnswerEvidenceMigrationIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT_610 = "00000000-0000-4000-8000-000000000610";
    private static final String ASSIGNMENT_612 = "00000000-0000-4000-8000-000000000612";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final String KP_511 = "00000000-0000-4000-8000-000000000511";

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("answer_evidence_migration")
            .withUsername("ae_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway flyway = Flyway.configure().dataSource(dataSource).load();
        // V24（快照失败标记）后迁移总数为 24；此处保持"精确计数"强度，不做放宽。
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(24);
        jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void clearEvidenceTables() {
        // 只清理本测试自己写入的两张表；V21 回填的映射数据必须保留（V21 的用例依赖它）。
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
    }

    @Test
    @DisplayName("V21：is_primary 列存在，试点回填把 …510 标为主、…511 标为非主")
    void primaryMappingIsSeeded() {
        assertThat(columnType("assignment_knowledge_points", "is_primary")).isEqualTo("tinyint");

        assertThat(jdbc.queryForObject(
                "SELECT is_primary FROM assignment_knowledge_points WHERE assignment_id=? AND knowledge_point_id=?",
                Integer.class, ASSIGNMENT_610, KP_510)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT is_primary FROM assignment_knowledge_points WHERE assignment_id=? AND knowledge_point_id=?",
                Integer.class, ASSIGNMENT_612, KP_510)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT is_primary FROM assignment_knowledge_points WHERE assignment_id=? AND knowledge_point_id=?",
                Integer.class, ASSIGNMENT_610, KP_511)).isZero();

        // 每作业至多一个主知识点（V21 的回填结果本身必须满足）
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                  SELECT assignment_id FROM assignment_knowledge_points
                  WHERE is_primary = 1 GROUP BY assignment_id HAVING COUNT(*) > 1
                ) t
                """, Integer.class)).isZero();
    }

    @Test
    @DisplayName("V22：check_rule_snapshot 建表且 CHECK 生效")
    void ruleSnapshotTableEnforcesInvariants() {
        assertThat(tableExists("check_rule_snapshot")).isTrue();
        assertThat(columnType("check_rule_snapshot", "primary_knowledge_point_id")).isEqualTo("char");
        assertThat(columnType("check_rule_snapshot", "rule_set_hash")).isEqualTo("char");

        // revision 必须 > 0
        assertThatThrownBy(() -> insertSnapshot("00000000-0000-4000-8000-0000000a0001", 0, 1, 3))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_check_rule_snapshot_revision");
        // total_rules 必须 > 0
        assertThatThrownBy(() -> insertSnapshot("00000000-0000-4000-8000-0000000a0002", 1, 1, 0))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_check_rule_snapshot_rules");
        // 合法行可插入
        insertSnapshot("00000000-0000-4000-8000-0000000a0003", 1, 1, 3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM check_rule_snapshot", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("V23：answer_evidence 的 outcome 支持 not_applicable（长度足够）")
    void outcomeAcceptsNotApplicable() {
        // VARCHAR(8) 会在此失败；VARCHAR(16) 必须通过
        insertEvidence("00000000-0000-4000-8000-0000000b0001", "00000000-0000-4000-8000-0000000c0001",
                KP_510, 1, "not_applicable", "unknown", 0, null, 1, "invalid_execution");
        assertThat(jdbc.queryForObject(
                "SELECT outcome FROM answer_evidence WHERE id='00000000-0000-4000-8000-0000000b0001'",
                String.class)).isEqualTo("not_applicable");
    }

    @Test
    @DisplayName("V23：临时态与派生一致性的四个 CHECK 真的拒绝矛盾数据")
    void derivedConsistencyChecksRejectContradictions() {
        // 未定（resolved=0）却写 unassisted → 被 ck_answer_evidence_provisional 拒绝
        assertThatThrownBy(() -> insertEvidence("00000000-0000-4000-8000-0000000b0011",
                "00000000-0000-4000-8000-0000000c0011", KP_510, 1, "correct",
                "unassisted", 0, 0, 1, "valid_unassisted"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_answer_evidence_provisional");

        // unassisted 却带提示层级 → 被 ck_answer_evidence_unassisted_no_hint 拒绝
        assertThatThrownBy(() -> insertEvidence("00000000-0000-4000-8000-0000000b0012",
                "00000000-0000-4000-8000-0000000c0012", KP_510, 1, "correct",
                "unassisted", 1, 2, 1, "valid_unassisted"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_answer_evidence_unassisted_no_hint");

        // hinted 却无提示层级（NULL）→ 被 ck_answer_evidence_hinted_has_hint 拒绝
        assertThatThrownBy(() -> insertEvidence("00000000-0000-4000-8000-0000000b0013",
                "00000000-0000-4000-8000-0000000c0013", KP_510, 1, "correct",
                "hinted", 1, null, 1, "hinted_correct"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_answer_evidence_hinted_has_hint");

        // 合法组合可插入
        insertEvidence("00000000-0000-4000-8000-0000000b0014", "00000000-0000-4000-8000-0000000c0014",
                KP_510, 1, "correct", "unassisted", 1, 0, 1, "valid_unassisted");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE independence='unassisted'",
                Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("V23：两个唯一键分别防住重复来源与重复 current 证据")
    void uniqueKeysRejectDuplicates() {
        // 同一 check + 同一知识点 → uq_answer_evidence_source 拒绝
        insertEvidence("00000000-0000-4000-8000-0000000b0021", "00000000-0000-4000-8000-0000000c0021",
                KP_510, 1, "correct", "unassisted", 1, 0, 1, "valid_unassisted");
        assertThatThrownBy(() -> insertEvidence("00000000-0000-4000-8000-0000000b0022",
                "00000000-0000-4000-8000-0000000c0021", KP_510, 1, "wrong",
                "unassisted", 1, 0, 0, "valid_unassisted"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("uq_answer_evidence_source");

        // 同一学生×作业×知识点 第二条 current → uq_answer_evidence_current 拒绝
        assertThatThrownBy(() -> insertEvidence("00000000-0000-4000-8000-0000000b0023",
                "00000000-0000-4000-8000-0000000c0023", KP_510, 1, "correct",
                "unassisted", 1, 0, 1, "valid_unassisted"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("uq_answer_evidence_current");

        // 把旧行置为非 current 后，可插入新 current（这正是 supersede 的做法）
        jdbc.update("UPDATE answer_evidence SET is_current=0 WHERE assignment_check_id='00000000-0000-4000-8000-0000000c0021'");
        insertEvidence("00000000-0000-4000-8000-0000000b0024", "00000000-0000-4000-8000-0000000c0024",
                KP_510, 2, "correct", "unassisted", 1, 0, 1, "valid_unassisted");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE is_current=1", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("V23：evidence_task_failure 的 CHECK 与唯一键生效")
    void taskFailureTableEnforcesInvariants() {
        assertThat(tableExists("evidence_task_failure")).isTrue();

        jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('write:abc','write',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """);
        // 非法 task_kind
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('write:bad','nope',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_evidence_task_kind");
        // 负数 attempts
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('write:neg','write',-1,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("ck_evidence_task_attempts");
        // 主键防重
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO evidence_task_failure(task_key,task_kind,attempts,next_attempt_at,quarantined,created_at,updated_at)
                VALUES('write:abc','write',0,UTC_TIMESTAMP(),0,UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("PRIMARY");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static boolean tableExists(String table) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?
                """, Integer.class, table);
        return count != null && count > 0;
    }

    private static String columnType(String table, String column) {
        return jdbc.queryForObject("""
                SELECT DATA_TYPE FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
                """, String.class, table, column);
    }

    private static void insertSnapshot(String id, int revision, int policyVersion, int totalRules) {
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,?,'course-check-v1',NULL,JSON_OBJECT('kind','web_lab'),REPEAT('a',64),?,UTC_TIMESTAMP())
                """, id, ASSIGNMENT_610, "00000000-0000-4000-8000-0000000e0001", revision, policyVersion, totalRules);
    }

    private static void insertEvidence(String id, String checkId, String knowledgePoint, int revision,
                                       String outcome, String independence, int resolved, Integer hintLevel,
                                       int isCurrent, String quality) {
        jdbc.update("""
                INSERT INTO answer_evidence(id,student_id,offering_id,assignment_id,knowledge_point_id,
                    submission_id,assignment_check_id,workspace_revision,policy_version,checker_version,
                    rule_set_hash,total_rules,failed_rules,failed_rule_ids,outcome,error_class,
                    independence,initial_independence,independence_basis,independence_resolved,resolved_at,
                    hint_level,evidence_quality,is_current,occurred_at)
                VALUES(?,?,?,?,?,NULL,?,?,1,'course-check-v1',REPEAT('a',64),3,1,JSON_ARRAY('viewport'),
                    ?,NULL,?,?,'no_hint_policy_enabled_at_submit',?,NULL,?,?,?,UTC_TIMESTAMP())
                """, id, "00000000-0000-4000-8000-0000000e0001", OFFERING, ASSIGNMENT_610, knowledgePoint,
                checkId, revision, outcome, independence, independence, resolved, hintLevel, quality, isCurrent);
    }
}
