package com.learningplatform.modules.learner.context;

import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.analytics.service.KnowledgeService;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 Spring 应用接线（LearnerWiringEnabledIT）。使用真实 CourseAccess 与 Mapper，不替换 requireStudent。
 */
@SpringBootTest(properties = {
        "AI_WORKER_ENABLED=false",
        "AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters",
        "learner-model.enabled=true"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LearnerWiringEnabledIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String OTHER_OFFERING = "00000000-0000-4000-8000-0000000002ff";
    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String KP = "00000000-0000-4000-8000-000000000510";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("learner_wiring_learnerwiringenabledit")
            .withUsername("lw_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4", "--default-time-zone=+00:00");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired LearnerContextProvider provider;
    @Autowired KnowledgeV3Service v3;
    @Autowired KnowledgeMapper knowledgeMapper;

    private final String student = UUID.randomUUID().toString();
    private final String inactive = UUID.randomUUID().toString();
    private final String teacher = UUID.randomUUID().toString();
    private final String outsider = UUID.randomUUID().toString();

    private void user(String id, String role) {
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'测试用户','TEST_ONLY',JSON_ARRAY(?),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, "lw." + id.substring(0, 8), role);
    }

    private void member(String id, String role, String status) {
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,?,?,UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, id, role, status);
    }

    private UserDTO u(String id, String role) {
        return new UserDTO(id, "lw." + id.substring(0, 6), "测试用户", List.of(role));
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM help_replies");
        jdbc.update("DELETE FROM help_requests");
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM assignment_checks");
        jdbc.update("DELETE FROM workspaces");
        jdbc.update("DELETE FROM offering_members WHERE user_id IN (?,?,?)", student, inactive, teacher);
        jdbc.update("DELETE FROM users WHERE id IN (?,?,?)", student, inactive, teacher);

        user(student, "student");   member(student, "student", "active");
        user(inactive, "student");  member(inactive, "student", "inactive");
        user(teacher, "teacher");   member(teacher, "teacher", "active");
    }

    @Test
    @DisplayName("真实接线：Provider 存在，开关状态与配置一致")
    void providerIsAlwaysAvailable() {
        assertThat(provider).isNotNull();
        assertThat(v3.enabled()).isEqualTo(true);
    }

    @Test
    @DisplayName("合法学生可读取自己的学习状态（默认关闭时仍可用）")
    void activeStudentCanReadOwnState() {
        LearnerContext ctx = provider.forKnowledgePoint(u(student, "student"), OFFERING, student, KP);
        assertThat(ctx.studentId()).isEqualTo(student);
        assertThat(ctx.knowledgePointId()).isEqualTo(KP);
        // 启用后必须走实际计算分支，而不是直接返回 DISABLED
        assertThat(ctx.experimentalModelStatus()).isNotEqualTo("DISABLED");
        assertThat(ctx.experimentalModelStatus()).isIn("INSUFFICIENT_EVIDENCE", "UNSUPPORTED_EVIDENCE");
    }

    @Test
    @DisplayName("权限：非成员、失效成员、角色不匹配、跨学生、跨课程、批量越权全部拒绝")
    void permissionsEnforced() {
        // 跨学生
        assertThatThrownBy(() -> provider.forKnowledgePoint(u(teacher, "teacher"), OFFERING, student, KP))
                .isInstanceOf(SecurityException.class);
        // 非成员（不在 offering_members）
        assertThatThrownBy(() -> provider.forKnowledgePoint(u(outsider, "student"), OFFERING, outsider, KP))
                .isInstanceOf(SecurityException.class);
        // 失效成员
        assertThatThrownBy(() -> provider.forKnowledgePoint(u(inactive, "student"), OFFERING, inactive, KP))
                .isInstanceOf(SecurityException.class);
        // 角色不匹配：教师身份访问学生接口
        assertThatThrownBy(() -> provider.forKnowledgePoint(u(teacher, "teacher"), OFFERING, teacher, KP))
                .isInstanceOf(SecurityException.class);
        // 跨课程
        assertThatThrownBy(() -> provider.forKnowledgePoint(u(student, "student"), OTHER_OFFERING, student, KP))
                .isInstanceOf(SecurityException.class);
        // 批量查询含越权知识点
        assertThatThrownBy(() -> provider.forKnowledgePoints(u(student, "student"), OFFERING, student,
                List.of(KP, UUID.randomUUID().toString()))).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("平台学生角色与课程成员角色不匹配：拒绝")
    void roleMismatchRejected() {
        // 平台角色 student，但课程成员角色是 teacher
        String mismatch = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'错配用户','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, mismatch, "lw." + mismatch.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'teacher','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, mismatch);
        try {
            assertThatThrownBy(() -> provider.forKnowledgePoint(u(mismatch, "student"), OFFERING, mismatch, KP))
                    .isInstanceOf(SecurityException.class);
        } finally {
            jdbc.update("DELETE FROM offering_members WHERE user_id = ?", mismatch);
            jdbc.update("DELETE FROM users WHERE id = ?", mismatch);
        }
    }
    @Test
    @DisplayName("knowledge-v2 规则状态：有进行中作业且证据不足时返回 learning（与原逻辑一致）")
    void inProgressYieldsLearning() {
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,1,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                ON DUPLICATE KEY UPDATE revision=revision
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, student);

        int inProgress = knowledgeMapper.inProgress(student, OFFERING, KP);
        assertThat(inProgress).isGreaterThan(0);
        assertThat(KnowledgeService.state(List.of(), true)).isEqualTo("learning");

        LearnerContext ctx = provider.forKnowledgePoint(u(student, "student"), OFFERING, student, KP);
        assertThat(ctx.ruleState()).isEqualTo("learning");
    }
}