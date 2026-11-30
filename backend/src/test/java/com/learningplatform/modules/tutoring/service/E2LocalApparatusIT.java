package com.learningplatform.modules.tutoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentService;
import com.learningplatform.modules.courses.service.CourseService;
import com.learningplatform.modules.checks.CheckService;
import com.learningplatform.modules.checks.CheckWorker;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import com.learningplatform.modules.tutoring.provider.ConfiguredTutoringProvider;
import com.learningplatform.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.*;

/**
 * E2 research apparatus acceptance, not a model ablation experiment.
 * The DB and tasks are synthetic and isolated. All six representative scopes retain the DEFAULT
 * tutoring policy; the sole generation provider is an in-process test double. The published
 * material and a real local web-check result travel through production services.
 */
@SpringBootTest(properties = {
        "AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters",
        "AI_WORKER_ENABLED=false", "AI_EXTERNAL_ENABLED=false", "AI_DATA_APPROVED=false",
        "AI_PROVIDER_ENDPOINT=", "AI_PROVIDER_KEY=", "AI_PROVIDER_MODEL=", "AI_ABLATION_DISABLE=",
        "checks.enabled=true", "checks.poll-ms=500", "checks.web-image=lms-web-check:1"
})
@Testcontainers
@EnabledIfSystemProperty(named = "checks.it.runners", matches = "true")
@Import(E2LocalApparatusIT.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class E2LocalApparatusIT {
    private static final Instant NOW = Instant.parse("2026-11-28T08:00:00Z");
    private static final String TITLE = "主标题检查";
    private static final String MATERIAL = "E2 合成讲义：先观察页面的标题层级和阅读顺序。";
    private static final String ARCHIVED = "E2_ARCHIVED_FIXTURE_MATERIAL";
    @Container static final MySQLContainer mysql = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("e2_local_apparatus")
            .withUsername("e2_local")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00", "--transaction-isolation=READ-COMMITTED");

    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", mysql::getJdbcUrl);
        r.add("spring.datasource.username", mysql::getUsername);
        r.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired CourseService courses;
    @Autowired AssignmentService assignments;
    @Autowired CheckService checks;
    @Autowired CheckWorker checkWorker;
    @Autowired TutoringService tutoring;
    @Autowired TutoringWorker worker;
    @Autowired LocalProvider provider;
    @Autowired ConfiguredTutoringProvider externalProvider;

    @Test
    void actualPublishedMaterialAndCheckSnapshotReachDefaultTutorWithSixSeparateScopes() throws Exception {
        assertThat(externalProvider.available()).as("external adapter must be disabled").isFalse();
        var teacher = user("teacher");
        String term = id(), course = id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term, "E2合成学期", ts(NOW.minusSeconds(10000)), ts(NOW.plusSeconds(900000)), ts(NOW), ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course, id(), "E2", "E2本地研究课", "完全合成材料", teacher.id(), ts(NOW), ts(NOW));
        String offering = courses.createOffering(teacher, Map.of("courseId", course, "termId", term,
                "title", "E2本地研究班", "groupName", "合成班", "progressUnit", "chapter"), "e2-local").id();
        String chapter = courses.createChapter(teacher, offering, Map.of("number", 1, "title", "标题层级",
                "summary", "合成章节", "isRequired", true), "e2-local").id();
        courses.publishChapter(teacher, chapter, "e2-local");
        String resource = resource(teacher, chapter, "标题层级讲义", MATERIAL, 1);
        String archived = resource(teacher, chapter, "已归档合成讲义", ARCHIVED, 2);
        courses.archiveResource(teacher, archived, "e2-local");

        // Use the same ordinary published task for six separate synthetic learners.
        // No experimental policy variation is executed in this test.
        String assignment = assignments.createAssignment(teacher, offering, assignmentBody(chapter), "e2-local").id();
        var rule = new HashMap<String, Object>();
        rule.put("id", "heading"); rule.put("title", TITLE); rule.put("selector", "h1");
        rule.put("check", "exists"); rule.put("expected", null); rule.put("property", null); rule.put("width", 390);
        checks.savePolicy(teacher, assignment, Map.of("baseVersion", 0,
                "config", Map.of("kind", "web_lab", "rules", List.of(rule))));
        assignments.publishAssignment(teacher, assignment, "e2-local");
        var tutoringPolicy = TutoringRulesTest.policy();
        tutoringPolicy.put("baseVersion", 0);
        tutoring.updatePolicy(teacher, assignment, tutoringPolicy);
        var invite = courses.createInvite(teacher, offering, Map.of("expiresAt", NOW.plusSeconds(5000).toString(),
                "maxUses", 10), "e2-local");
        var learners = new ArrayList<UserDTO>();
        var sessions = new ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            var learner = user("student");
            learners.add(learner);
            courses.enroll(learner, Map.of("inviteCode", invite.inviteCode()), "e2-local");
            sessions.add((String) tutoring.create(learner, Map.of("assignmentId", assignment)).get("id"));
        }
        assertThat(sessions).doesNotHaveDuplicates();

        var first = learners.getFirst();
        String firstSession = sessions.getFirst();
        save(first, assignment, 0, "<main><p>合成版面</p></main>");
        var accepted = checks.create(first, assignment, Map.of("workspaceRevision", 1));
        var check = awaitCheck(first, accepted.checkId());
        assertThat(check.workspaceRevision()).isEqualTo(1);
        assertThat(check.status()).isEqualTo("completed");
        assertThat(check.result()).containsEntry("passed", 0).containsEntry("total", 1);
        var items = (List<?>) check.result().get("items");
        assertThat(items).hasSize(1);
        assertThat(((Map<?, ?>) items.getFirst()).get("status")).isEqualTo("fail");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assignment_checks WHERE id=? AND workspace_revision=1 AND status='completed'",
                Integer.class, accepted.checkId())).isEqualTo(1);
        // Same revision reuses the already-completed real check.
        assertThat(checks.create(first, assignment, Map.of("workspaceRevision", 1)).checkId()).isEqualTo(accepted.checkId());

        String q1 = send(first, firstSession, "ask", "如何观察标题层级？", null, 1);
        var r1 = complete(first, q1, 1);
        assertThat(provider.last().publicMaterials()).anyMatch(text -> text.contains(MATERIAL));
        assertThat(provider.last().publicMaterials()).noneMatch(text -> text.contains(ARCHIVED));
        assertThat(provider.last().checkFindings()).anyMatch(text -> text.contains(TITLE));
        assertThat(provider.last().history()).isEmpty();
        var citations = (List<?>) r1.get("citations");
        assertThat(citations).hasSize(1);
        assertThat(((Map<?, ?>) citations.getFirst()).get("resourceId")).isEqualTo(resource);

        String q2 = send(first, firstSession, "next_hint", "", "我已经观察了标题位置", 1);
        complete(first, q2, 2);
        assertThat(provider.last().history()).anyMatch(text -> text.contains("如何观察标题层级"));
        assertThat(provider.last().checkFindings()).anyMatch(text -> text.contains(TITLE));

        // Same group and conversation, newer saved revision, no check on this revision:
        // old successful check execution must not become a new-revision finding.
        save(first, assignment, 1, "<main><h1>合成标题</h1></main>");
        String q3 = send(first, firstSession, "next_hint", "", "我已修改并检查标题位置", 2);
        complete(first, q3, 3);
        assertThat(provider.last().checkFindings()).isEmpty();
        assertThat(provider.last().workspace()).contains("合成标题");
        assertThat(jdbc.queryForObject("SELECT highest_delivered_hint_level FROM tutoring_progress WHERE student_id=? AND assignment_id=?",
                Integer.class, first.id(), assignment)).isEqualTo(3);
        assertThatThrownBy(() -> send(first, firstSession, "next_hint", "", "我已经完成尝试", 2))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("HINT_LIMIT_REACHED"));

        // The other five learners begin with a clean scope. They must not inherit
        // any of learner one's progression, workspace diagnostics, history or quota.
        for (int i = 1; i < learners.size(); i++) {
            var learner = learners.get(i);
            String request = send(learner, sessions.get(i), "ask", "如何观察标题层级？", null, null);
            complete(learner, request, 1);
            assertThat(provider.last().history()).isEmpty();
            assertThat(provider.last().checkFindings()).isEmpty();
            assertThat(provider.last().publicMaterials()).anyMatch(text -> text.contains(MATERIAL));
            assertThat(jdbc.queryForObject("SELECT highest_delivered_hint_level FROM tutoring_progress WHERE student_id=? AND assignment_id=?",
                    Integer.class, learner.id(), assignment)).isEqualTo(1);
        }
        assertThat(provider.calls.size()).isEqualTo(8);
        // A replay of an already delivered request cannot generate or count again.
        worker.execute(q1);
        assertThat(provider.calls.size()).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE assignment_id=?", Integer.class, assignment)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE assignment_id=? AND status='completed'",
                Integer.class, assignment)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT student_id) FROM tutoring_requests WHERE assignment_id=?",
                Integer.class, assignment)).isEqualTo(6);
    }

    private String resource(UserDTO teacher, String chapter, String title, String body, int order) {
        var data = new HashMap<String, Object>();
        data.put("title", title); data.put("type", "markdown"); data.put("content", body);
        data.put("url", null); data.put("order", order);
        return courses.createResource(teacher, chapter, data, "e2-local").id();
    }

    private Map<String, Object> assignmentBody(String chapter) {
        var body = new HashMap<String, Object>();
        body.put("chapterId", chapter); body.put("title", "标题层级练习"); body.put("description", "观察标题结构");
        body.put("estimatedMinutes", 20); body.put("type", "web_lab"); body.put("isRequired", true);
        body.put("dueAt", NOW.plusSeconds(80000).toString()); body.put("lateUntil", null);
        body.put("allowResubmit", true); body.put("maxAttempts", 3); body.put("maxScore", 100);
        body.put("requirements", List.of("观察主标题"));
        body.put("rubric", List.of(Map.of("criterionId", "heading", "title", "标题", "description", "合理的标题结构", "maxScore", 100)));
        body.put("initialFiles", files("<main><p>合成版面</p></main>")); body.put("knowledgePointIds", List.of());
        return body;
    }

    private List<Map<String, String>> files(String html) {
        return List.of(Map.of("path", "index.html", "content", html), Map.of("path", "style.css", "content", ""),
                Map.of("path", "script.js", "content", ""));
    }

    private void save(UserDTO learner, String assignment, int revision, String html) {
        assignments.saveWorkspace(learner, assignment, Map.of("baseRevision", revision,
                "files", files(html), "activeFile", "index.html"), "e2-local");
    }

    private com.learningplatform.modules.checks.CheckStore.CheckView awaitCheck(UserDTO learner, String checkId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            checkWorker.scan();
            var view = checks.get(learner, checkId);
            if ("completed".equals(view.status()) || "failed".equals(view.status())) return view;
            Thread.sleep(250);
        }
        throw new AssertionError("Local check did not reach terminal state within 90s");
    }

    private String send(UserDTO learner, String session, String action, String content, String attempt, Integer revision) {
        var body = new HashMap<String, Object>();
        body.put("action", action); body.put("content", content);
        if (attempt != null) body.put("studentAttempt", attempt);
        if (revision != null) body.put("workspaceRevision", revision);
        return (String) tutoring.send(learner, session, body).get("tutoringRequestId");
    }

    private Map<?, ?> complete(UserDTO learner, String request, int expectedLevel) {
        worker.execute(request);
        var value = tutoring.request(learner, request);
        assertThat(value.get("status")).as("request must complete with local test provider").isEqualTo("completed");
        var result = (Map<?, ?>) value.get("result");
        assertThat(result.get("hintLevel")).isEqualTo(expectedLevel);
        assertThat(provider.last().hintLevel()).isEqualTo(expectedLevel);
        return result;
    }

    private UserDTO user(String role) {
        String id = id();
        var value = new UserDTO(id, role + id.substring(0, 8), "合成研究用户", List.of(role));
        jdbc.update("INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
                value.id(), value.username(), value.displayName(), "[\"" + role + "\"]", ts(NOW), ts(NOW));
        return value;
    }
    private static String id() { return UUID.randomUUID().toString(); }
    private static java.sql.Timestamp ts(Instant i) { return java.sql.Timestamp.from(i); }

    @TestConfiguration(proxyBeanMethods = false)
    static class Config {
        @Bean @Primary Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
        @Bean @Primary LocalProvider localProvider() { return new LocalProvider(); }
    }
    static class LocalProvider implements TutoringProvider {
        final List<Context> calls = new ArrayList<>();
        Context last() { return calls.getLast(); }
        @Override public boolean available() { return true; }
        @Override public Output generate(Context c) {
            calls.add(c);
            String hint = switch (c.hintLevel()) {
                case 1 -> "主标题检查：先观察页面的标题层级，你能指出当前最重要的标题吗？";
                case 2 -> "主标题检查：比较页面阅读顺序与文字层级，你看到的差异是什么？";
                default -> "先核对修改后的标题位置，再刷新页面描述观察结果。";
            };
            return new Output(c.allowedModes().getFirst(), c.hintLevel(), hint, "try_and_report", 20, 10);
        }
    }
}
