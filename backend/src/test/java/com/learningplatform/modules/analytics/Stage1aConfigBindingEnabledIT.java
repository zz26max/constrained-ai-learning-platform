package com.learningplatform.modules.analytics;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

/** 运行期 Spring 绑定：四个证据开关全开。 */
@SpringBootTest(properties = {
        "AI_WORKER_ENABLED=false",
        "AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters",
        "analytics.check-evidence-enabled=true",
        "analytics.evidence-backfill-enabled=true",
        "analytics.evidence-reconcile-enabled=true",
        "checks.enabled=true"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class Stage1aConfigBindingEnabledIT {    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP = "00000000-0000-4000-8000-000000000510";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("stage1a_cfg")
            .withUsername("cfg_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4", "--default-time-zone=+00:00");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AnswerEvidenceService service;

    @Autowired
    Environment environment;

    private String student;
    private String checkId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM assignment_checks WHERE assignment_id=?", ASSIGNMENT);
        student = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'绑定学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, student, "cfg." + student.substring(0, 8));
        // workspaces 受 fk_workspaces_student 约束（offering_id, student_id 必须在本班）
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, student);
        // assignment_checks 受 fk_checks_workspace 约束，必须先有工作区
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, student);
        checkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,policy_version,
                    checker_version,status,result,created_at,completed_at)
                VALUES(?,?,?,1,1,'course-check-v1','completed',
                    JSON_OBJECT('passed',3,'total',3,'items',JSON_ARRAY()),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student);
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,1,1,'course-check-v1',?,?,REPEAT('f',64),3,UTC_TIMESTAMP())
                """, checkId, ASSIGNMENT, student, KP,
                "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"check\":\"exists\",\"selector\":\"meta\",\"expected\":null,\"property\":null,\"width\":390}]}");
    }

    private int evidenceCount() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM answer_evidence", Integer.class);
        return n == null ? 0 : n;
    }    @Test
    @DisplayName("四个开关全部绑定为 true，且证据写入行为真的被打开")
    void switchesBoundAndBehaviourOn() {
        assertThat(environment.getProperty("analytics.check-evidence-enabled", Boolean.class)).isTrue();
        assertThat(environment.getProperty("analytics.evidence-backfill-enabled", Boolean.class)).isTrue();
        assertThat(environment.getProperty("analytics.evidence-reconcile-enabled", Boolean.class)).isTrue();
        assertThat(environment.getProperty("checks.enabled", Boolean.class)).isTrue();

        // 行为证明：总闸开启时 record() 真的落证据
        service.record(checkId);
        assertThat(evidenceCount()).as("总闸开启应产出证据").isEqualTo(1);
    }
}