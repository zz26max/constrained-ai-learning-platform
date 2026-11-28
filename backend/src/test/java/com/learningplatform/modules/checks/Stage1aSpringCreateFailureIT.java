package com.learningplatform.modules.checks;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.auth.dto.UserDTO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T5-D：**Spring 上下文级**事务故障验证。
 *
 * <p>与 C2 的 {@code Stage1aSnapshotFailureIT} 不同，本测试不手工 new 任何 Store：
 * 它启动真实 Spring 应用上下文，注入真实的 {@link CheckService} Bean（即 Spring 事务代理），
 * 由真实 {@code @Transactional} + 真实 {@code DataSourceTransactionManager} + 真实 MySQL 执行。</p>
 *
 * <p><b>故障注入方式</b>：在隔离的 Testcontainers 库里临时创建**测试专用触发器**，
 * 让 {@code check_rule_snapshot} / {@code evidence_task_failure} 的 INSERT 在数据库层失败。
 * 失败真实发生在 {@code CheckService.create} 正在使用的连接与事务上，
 * 不修改生产代码、不修改迁移、不 Mock 任何 Store。</p>
 */
@SpringBootTest(properties = {
        "checks.enabled=true",
        "analytics.check-evidence-enabled=true",
        "analytics.evidence-backfill-enabled=false",
        "analytics.evidence-reconcile-enabled=false",
        "AI_WORKER_ENABLED=false",
        "AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class Stage1aSpringCreateFailureIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_spring_create")
            .withUsername("sc_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4", "--default-time-zone=+00:00",
                    // 触发器需要该开关（容器内隔离实例，不涉及正式库）
                    "--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    CheckService checkService;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    private String student;
    private UserDTO user;
    private String workspaceId;

    @BeforeEach
    void seed() {
        dropTriggers();
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM evidence_task_failure");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        jdbc.update("DELETE FROM workspace_files WHERE workspace_id IN (SELECT id FROM workspaces WHERE assignment_id=?)", ASSIGNMENT);
        jdbc.update("DELETE FROM workspaces WHERE assignment_id=?", ASSIGNMENT);

        student = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'事务学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, student, "sc." + student.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, student);
        workspaceId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, workspaceId, OFFERING, ASSIGNMENT, student);
        jdbc.update("""
                INSERT INTO workspace_files(workspace_id,file_path,content)
                VALUES(?,'index.html','<!doctype html><html><head><title>t</title></head><body><h1>t</h1></body></html>')
                """, workspaceId);
        user = new UserDTO(student, "sc.test", "事务学生", java.util.List.of("student"));
    }

    @AfterEach
    void cleanup() {
        dropTriggers();
    }

    private void dropTriggers() {
        jdbc.execute("DROP TRIGGER IF EXISTS t5d_fail_snapshot");
        jdbc.execute("DROP TRIGGER IF EXISTS t5d_fail_marker");
    }

    private void failSnapshotInserts() {
        jdbc.execute("""
                CREATE TRIGGER t5d_fail_snapshot BEFORE INSERT ON check_rule_snapshot FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't5d injected snapshot failure'
                """);
    }

    private void failMarkerInserts() {
        jdbc.execute("""
                CREATE TRIGGER t5d_fail_marker BEFORE INSERT ON evidence_task_failure FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't5d injected marker failure'
                """);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("前置：Spring 上下文真实启动，CheckService 是事务代理，事务管理器为真实实现")
    void contextIsReal() {
        assertThat(context).isNotNull();
        assertThat(checkService).isNotNull();
        // 通过 Spring 代理调用（CGLIB/JDK 代理类，而非测试里 new 出来的对象）
        assertThat(checkService.getClass()).isNotEqualTo(CheckService.class);
        // Spring Boot 3+ 默认使用 JdbcTransactionManager（DataSourceTransactionManager 的子类）
        assertThat(transactionManager.getClass().getName()).contains("TransactionManager");
        assertThat(transactionManager).isInstanceOf(org.springframework.jdbc.support.JdbcTransactionManager.class);
        assertThat(count("SELECT COUNT(*) FROM flyway_schema_history")).isGreaterThanOrEqualTo(24);
    }

    @Test
    @DisplayName("场景 A：快照 INSERT 在数据库层失败 → create() 提交判题 + 落 snapshot 标记，不产证据")
    void snapshotFailureStillCommitsCheckWithMarker() {
        failSnapshotInserts();

        CheckService.Accepted accepted = checkService.create(user, ASSIGNMENT, Map.of("workspaceRevision", 1));

        assertThat(accepted).isNotNull();
        assertThat(accepted.checkId()).isNotBlank();

        // 1) 判题业务记录已提交
        assertThat(count("SELECT COUNT(*) FROM assignment_checks WHERE id=?", accepted.checkId())).isEqualTo(1);
        // 2) 快照确实没写进去
        assertThat(count("SELECT COUNT(*) FROM check_rule_snapshot WHERE assignment_check_id=?", accepted.checkId()))
                .isZero();
        // 3) 失败标记存在且被隔离
        Map<String, Object> marker = jdbc.queryForMap(
                "SELECT * FROM evidence_task_failure WHERE task_key=?", "snapshot:" + accepted.checkId());
        assertThat(marker.get("task_kind")).isEqualTo("snapshot");
        assertThat(marker.get("quarantined")).isEqualTo(1);
        assertThat(marker.get("last_error_at")).isNotNull();
        assertThat(String.valueOf(marker.get("last_error_code"))).isNotBlank();
        // 4) 不产生虚假学习证据
        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).isZero();
    }

    @Test
    @DisplayName("场景 B：快照与失败标记都失败 → create() 抛异常且整个业务事务回滚")
    void markerFailureRollsBackWholeCreate() {
        failSnapshotInserts();
        failMarkerInserts();

        assertThatThrownBy(() -> checkService.create(user, ASSIGNMENT, Map.of("workspaceRevision", 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("拒绝提交判题任务");

        // 整个事务回滚：判题行、快照、标记都不存在
        assertThat(count("SELECT COUNT(*) FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT))
                .as("判题记录必须回滚").isZero();
        assertThat(count("SELECT COUNT(*) FROM check_rule_snapshot")).isZero();
        assertThat(count("SELECT COUNT(*) FROM evidence_task_failure")).isZero();
        assertThat(count("SELECT COUNT(*) FROM answer_evidence")).isZero();
    }
}
