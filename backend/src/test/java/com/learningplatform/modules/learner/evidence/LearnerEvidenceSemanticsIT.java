package com.learningplatform.modules.learner.evidence;

import com.learningplatform.modules.learner.config.LearnerModelProperties;
import com.learningplatform.modules.learner.context.JdbcLearnerContextProvider;
import com.learningplatform.modules.learner.context.LearnerContext;
import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 MySQL 上的学习证据语义（R3a）。
 *
 * <p>业务图按 AnswerEvidenceChainIT / HelpIntegrationIT 的方式构造：
 * users → offering_members → workspaces → assignment_checks(提供作答时间) → answer_evidence，
 * 辅导交付使用 help_requests + help_replies（教师身份来自 offering_members）。
 *
 * <p>不修改迁移、不关闭约束、不伪造外键。
 */
@Testcontainers
class LearnerEvidenceSemanticsIT {

    private static final String ASSIGNMENT = "00000000-0000-4000-8000-000000000610";
    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String KP_510 = "00000000-0000-4000-8000-000000000510";
    private static final String STUDENT = UUID.randomUUID().toString();
    private static final String OTHER_STUDENT = UUID.randomUUID().toString();
    private static final String TEACHER = UUID.randomUUID().toString();
    private static final UserDTO USER_STUDENT = new UserDTO(STUDENT, "le.student", "测试学生", List.of("student"));
    private static final UserDTO USER_OTHER = new UserDTO(OTHER_STUDENT, "le.other", "其他学生", List.of("student"));
    private static final Instant T0 = Instant.parse("2026-06-01T00:00:00Z");

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("learner_evidence")
            .withUsername("le_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static LearnerEvidenceRepository repository;

    @BeforeAll
    static void migrate() {
        var ds = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway flyway = Flyway.configure().dataSource(ds).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(25);
        jdbc = new JdbcTemplate(ds);
        repository = new LearnerEvidenceRepository(ds);
        seedUser(STUDENT, "student");
        seedUser(OTHER_STUDENT, "student");
        seedUser(TEACHER, "teacher");
    }

    private static void seedUser(String id, String role) {
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'测试用户','TEST_ONLY',JSON_ARRAY(?),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, "le." + id.substring(0, 8), role);
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,?,'active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, id, role);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM help_replies");
        jdbc.update("DELETE FROM help_requests");
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM assignment_checks");
        jdbc.update("DELETE FROM workspaces");
    }

    /** 工作区（assignment_checks 的外键依赖）。 */
    private void workspace(int revision) {
        jdbc.update("""
                INSERT INTO workspaces(id,offering_id,assignment_id,student_id,revision,active_file,created_at,updated_at)
                VALUES(?,?,?,?,?,'index.html',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                ON DUPLICATE KEY UPDATE revision=VALUES(revision)
                """, UUID.randomUUID().toString(), OFFERING, ASSIGNMENT, STUDENT, revision);
    }

    /** 判题记录：其 created_at 就是可信的作答/快照时间。 */
    private String check(int revision, Instant attemptAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,checker_version,
                    status,created_at,completed_at)
                VALUES(?,?,?,?,'course-check-v1','completed',?,?)
                """, id, ASSIGNMENT, STUDENT, revision,
                java.sql.Timestamp.from(attemptAt), java.sql.Timestamp.from(attemptAt.plusSeconds(5)));
        jdbc.update("""
                INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                    policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                VALUES(?,?,?,?,1,'course-check-v1',?,JSON_OBJECT('kind','web_lab'),REPEAT('a',64),3,?)
                """, id, ASSIGNMENT, STUDENT, revision, KP_510, java.sql.Timestamp.from(attemptAt));
        return id;
    }

    private void evidence(String id, String checkId, int revision, String outcome, String independence,
                          int hintLevel, Instant attemptAt, Instant writtenAt, boolean current) {
        jdbc.update("""
                INSERT INTO answer_evidence(id,student_id,offering_id,assignment_id,knowledge_point_id,
                    submission_id,assignment_check_id,workspace_revision,policy_version,checker_version,
                    rule_set_hash,total_rules,failed_rules,failed_rule_ids,outcome,error_class,
                    independence,initial_independence,independence_basis,independence_resolved,resolved_at,
                    hint_level,evidence_quality,is_current,occurred_at)
                VALUES(?,?,?,?,?,NULL,?,?,1,'course-check-v1',REPEAT('a',64),3,1,JSON_ARRAY('viewport'),
                    ?,NULL,?,?,'test',1,?,?,'resolved',?,?)
                """, id, STUDENT, OFFERING, ASSIGNMENT, KP_510, checkId, revision, outcome, independence,
                independence, java.sql.Timestamp.from(writtenAt), hintLevel,
                current ? 1 : 0, java.sql.Timestamp.from(writtenAt));
    }

    /** 求助请求（含 V12 的全部 NOT NULL 字段）。 */
    private String helpRequest(Instant createdAt, Integer workspaceRevision) {
        String id = UUID.randomUUID().toString();
        // ck_help_snapshot：有 revision 时必须同时给出 shared_snapshot_expires_at
        java.sql.Timestamp expires = workspaceRevision == null
                ? null : java.sql.Timestamp.from(createdAt.plusSeconds(7 * 24 * 3600));
        jdbc.update("""
                INSERT INTO help_requests(id,offering_id,assignment_id,student_id,title,content,student_attempt,
                    workspace_revision,shared_snapshot_expires_at,shared_tutoring_request_ids,issue_tags,status,created_at,updated_at)
                VALUES(?,?,?,?,'循环终止条件','请帮我看看循环边界','for(i=0;i<n;i++){}',?,?,JSON_ARRAY(),JSON_ARRAY('logic'),'open',?,?)
                """, id, OFFERING, ASSIGNMENT, STUDENT, workspaceRevision, expires,
                java.sql.Timestamp.from(createdAt), java.sql.Timestamp.from(createdAt));
        return id;
    }

    /** 教师真实回复（作者必须是 offering 内的教师成员）。 */
    private void teacherReply(String requestId, Instant repliedAt) {
        jdbc.update("""
                INSERT INTO help_replies(id,help_request_id,offering_id,author_id,content,created_at)
                VALUES(?,?,?,?,'边界要包含等号，再检查 i<=n',?)
                """, UUID.randomUUID().toString(), requestId, OFFERING, TEACHER,
                java.sql.Timestamp.from(repliedAt));
    }

    private void clearEvidenceChain() {
        jdbc.update("DELETE FROM help_replies");
        jdbc.update("DELETE FROM help_requests");
        jdbc.update("DELETE FROM answer_evidence");
        jdbc.update("DELETE FROM check_rule_snapshot");
        jdbc.update("DELETE FROM assignment_checks");
        jdbc.update("DELETE FROM workspaces");
    }

    // ---------------------------------------------------------------- 辅导时序

    @Test
    @DisplayName("仅发起求助、无回复：不构成辅导介入")
    void requestWithoutReplyIsNotAssistance() {
        clearEvidenceChain();
        helpRequest(T0, 1);
        workspace(1);
        String c = check(1, T0.plusSeconds(10));
        evidence("e1", c, 1, "wrong", "hinted", 2, T0.plusSeconds(10), T0.plusSeconds(30), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("ASSISTANCE_TIMING_UNVERIFIED"));
    }

    @Test
    @DisplayName("教师回复早于作答：映射 H")
    void teacherReplyBeforeAnswerMapsToH() {
        clearEvidenceChain();
        String h = helpRequest(T0, 1);
        teacherReply(h, T0.plusSeconds(5));
        workspace(1);
        String c = check(1, T0.plusSeconds(100));
        evidence("e1", c, 1, "wrong", "hinted", 2, T0.plusSeconds(100), T0.plusSeconds(102), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).hasSize(1);
        assertThat(out.observations().get(0).hinted()).isTrue();
    }

    @Test
    @DisplayName("回复晚于作答（但早于证据写入）：不得判为 H")
    void teacherReplyBetweenAttemptAndWriteIsNotH() {
        clearEvidenceChain();
        String h = helpRequest(T0, 1);
        // 作答在 +100，回复在 +200，证据写入在 +300
        teacherReply(h, T0.plusSeconds(200));
        workspace(1);
        String c = check(1, T0.plusSeconds(100));
        evidence("e1", c, 1, "wrong", "hinted", 2, T0.plusSeconds(100), T0.plusSeconds(300), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("ASSISTANCE_TIMING_UNVERIFIED"));
    }

    @Test
    @DisplayName("unassisted 但已有更早回复：判矛盾并排除")
    void unassistedContradicted() {
        clearEvidenceChain();
        String h = helpRequest(T0, 1);
        teacherReply(h, T0.plusSeconds(5));
        workspace(1);
        String c = check(1, T0.plusSeconds(100));
        evidence("e1", c, 1, "correct", "unassisted", 0, T0.plusSeconds(100), T0.plusSeconds(102), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("INDEPENDENCE_CONTRADICTED"));
    }

    @Test
    @DisplayName("辅导版本与作答版本不匹配：不作为该次介入证据")
    void revisionMismatchIgnored() {
        clearEvidenceChain();
        String h = helpRequest(T0, 2);          // 求助关联 revision 2
        teacherReply(h, T0.plusSeconds(5));
        workspace(1);
        String c = check(1, T0.plusSeconds(100)); // 作答在 revision 1
        evidence("e1", c, 1, "wrong", "hinted", 2, T0.plusSeconds(100), T0.plusSeconds(102), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("ASSISTANCE_UNCONFIRMED_VERSION"));
    }

    @Test
    @DisplayName("辅导缺工作区版本：保守忽略，不归为 H 也不归为 U")
    void revisionMissingIgnored() {
        clearEvidenceChain();
        String h = helpRequest(T0, null);       // 无版本
        teacherReply(h, T0.plusSeconds(5));
        workspace(1);
        String c = check(1, T0.plusSeconds(100));
        evidence("e1", c, 1, "wrong", "hinted", 2, T0.plusSeconds(100), T0.plusSeconds(102), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("ASSISTANCE_UNCONFIRMED_VERSION"));
    }

    // ---------------------------------------------------------------- 状态与降级

    @Test
    @DisplayName("无可信作答时间：全部排除，返回 UNSUPPORTED_EVIDENCE")
    void attemptTimeUnknownIsUnsupported() {
        clearEvidenceChain();
        jdbc.update("""
                INSERT INTO answer_evidence(id,student_id,offering_id,assignment_id,knowledge_point_id,
                    submission_id,assignment_check_id,workspace_revision,policy_version,checker_version,
                    rule_set_hash,total_rules,failed_rules,failed_rule_ids,outcome,error_class,
                    independence,initial_independence,independence_basis,independence_resolved,resolved_at,
                    hint_level,evidence_quality,is_current,occurred_at)
                VALUES('e-no-check',?,?,?,?,NULL,'missing-check-id',1,1,'course-check-v1',REPEAT('a',64),3,1,
                    JSON_ARRAY('viewport'),'correct',NULL,'unassisted','unassisted','test',1,?,
                    0,'resolved',1,?)
                """, STUDENT, OFFERING, ASSIGNMENT, KP_510,
                java.sql.Timestamp.from(T0.plusSeconds(10)), java.sql.Timestamp.from(T0.plusSeconds(10)));

        var provider = provider(true, true);
        LearnerContext ctx = provider.forKnowledgePoint(USER_STUDENT, OFFERING, STUDENT, KP_510);
        assertThat(ctx.experimentalModelStatus()).isEqualTo("UNSUPPORTED_EVIDENCE");
        assertThat(ctx.validEvidenceCount()).isZero();
    }

    @Test
    @DisplayName("有合法判题但有效观测不足：返回 INSUFFICIENT_EVIDENCE")
    void insufficientEvidenceIsExplicit() {
        clearEvidenceChain();
        workspace(1);
        String c = check(1, T0);
        evidence("e1", c, 1, "correct", "unassisted", 0, T0, T0.plusSeconds(2), true);

        var provider = provider(true, true);
        LearnerContext ctx = provider.forKnowledgePoint(USER_STUDENT, OFFERING, STUDENT, KP_510);
        assertThat(ctx.validEvidenceCount()).isEqualTo(1);
        assertThat(ctx.experimentalModelStatus()).isEqualTo("INSUFFICIENT_EVIDENCE");
    }

    @Test
    @DisplayName("not_applicable 不进入 BKT，也不当作错误")
    void notApplicableExcluded() {
        clearEvidenceChain();
        workspace(1);
        String c = check(1, T0);
        evidence("e1", c, 1, "not_applicable", "unassisted", 0, T0, T0.plusSeconds(2), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("OUTCOME_NOT_GRADED"));
    }

    @Test
    @DisplayName("授权：跨学生、跨课程、知识点不属课程均拒绝；关闭时仍校验")
    void authorizationEnforced() {
        var off = provider(false, false);
        assertThatThrownBy(() -> off.forKnowledgePoint(USER_OTHER, OFFERING, STUDENT, KP_510))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> off.forKnowledgePoint(USER_STUDENT, UUID.randomUUID().toString(), STUDENT, KP_510))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> off.forKnowledgePoint(USER_STUDENT, OFFERING, STUDENT, UUID.randomUUID().toString()))
                .isInstanceOf(SecurityException.class);

        LearnerContext ctx = off.forKnowledgePoint(USER_STUDENT, OFFERING, STUDENT, KP_510);
        assertThat(ctx.experimentalModelStatus()).isEqualTo("DISABLED");
        assertThat(ctx.experimentalModelNote()).contains("未计算");
    }

    @Test
    @DisplayName("已交付但版本无法确认：不得归为 U，也不得归为 H")
    void unconfirmedVersionExcluded() {
        clearEvidenceChain();
        String h = helpRequest(T0, null);        // 求助未记录版本
        teacherReply(h, T0.plusSeconds(5));      // 但教师确实回复了
        workspace(1);
        String c = check(1, T0.plusSeconds(100));
        evidence("e1", c, 1, "correct", "unassisted", 0, T0.plusSeconds(100), T0.plusSeconds(102), true);

        var out = EvidenceAdapter.adapt(repository.evidenceFor(STUDENT, OFFERING, KP_510),
                repository.assistanceFor(STUDENT, List.of(ASSIGNMENT)));
        assertThat(out.observations()).isEmpty();
        assertThat(out.excluded()).anyMatch(x -> x.reason().equals("ASSISTANCE_UNCONFIRMED_VERSION"));
    }

    @Test
    @DisplayName("多知识点：证据按知识点正确归属")
    void multiKnowledgePoint() {
        clearEvidenceChain();
        workspace(1);
        String c = check(1, T0);
        evidence("e1", c, 1, "correct", "unassisted", 0, T0, T0.plusSeconds(2), true);
        assertThat(repository.evidenceFor(STUDENT, OFFERING, KP_510)).hasSize(1);
        assertThat(repository.evidenceFor(STUDENT, OFFERING, KP_510).get(0).correct()).isTrue();
        // 另一个知识点不应看到该条证据
        assertThat(repository.evidenceFor(STUDENT, OFFERING, "00000000-0000-4000-8000-000000000511")).isEmpty();
    }

    private JdbcLearnerContextProvider provider(boolean enabled, boolean probability) {        CourseAccess access = new CourseAccess(null) {
            @Override
            public Context requireStudent(UserDTO user, String offeringId, boolean write) {
                if (!OFFERING.equals(offeringId)
                        || !(STUDENT.equals(user.id()) || OTHER_STUDENT.equals(user.id()))) {
                    throw new com.learningplatform.common.exception.BusinessException(
                            org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN", "权限不足。");
                }
                return null;
            }
        };
        KnowledgeMapper mapper = org.mockito.Mockito.mock(KnowledgeMapper.class);
        org.mockito.Mockito.when(mapper.recent(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(java.util.List.of());
        return new JdbcLearnerContextProvider(repository, new KnowledgeV3Service(enabled),
                new LearnerModelProperties(enabled, probability), access, mapper);
    }
}
