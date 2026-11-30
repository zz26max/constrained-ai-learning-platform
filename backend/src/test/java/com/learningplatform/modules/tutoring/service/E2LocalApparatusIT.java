package com.learningplatform.modules.tutoring.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
        provider.calls.clear();
        provider.diagnosticLabel = null;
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

    /**
     * Exercise every frozen task and question variant through real workspace persistence,
     * published chapter material, and the default tutoring chain. This is a local capability
     * test, not a model quality or ablation result. No per-task diagnostic gold/check result
     * is invented; the separate representative checker test above covers that real chain.
     */
    @Test
    @SuppressWarnings("unchecked")
    void allFortyCorpusTasksAndTwoHundredDefaultRequestsReachLocalProvider() throws Exception {
        provider.calls.clear();
        provider.diagnosticLabel = null;
        assertThat(externalProvider.available()).isFalse();
        Path cwd = Path.of(System.getProperty("user.dir"));
        Path corpus = cwd.resolve("../docs/features/experiment-corpus").normalize();
        if (!Files.isDirectory(corpus)) corpus = cwd.resolve("docs/features/experiment-corpus");
        assertThat(corpus).isDirectory();
        var teacher = user("teacher");
        String term = id(), course = id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term, "E2全量合成学期", ts(NOW.minusSeconds(10000)), ts(NOW.plusSeconds(900000)), ts(NOW), ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course, id(), "E2", "E2全量合成课", "仅离线预验收", teacher.id(), ts(NOW), ts(NOW));
        String offering = courses.createOffering(teacher, Map.of("courseId", course, "termId", term,
                "title", "E2全量离线能力测试", "groupName", "合成范围", "progressUnit", "chapter"), "e2-local").id();
        var materialText = Map.of(
                "html", "先阅读页面结构、标签语义和浏览器中的实际元素。",
                "css", "先比较不同视口的布局与实际样式，逐项验证观察结果。",
                "event", "先记录用户操作和事件发生顺序，再比较预期行为。",
                "sql", "先确认查询所需字段与数据类型，对比预期和实际结果。");
        var categories = List.of("html", "css", "event", "sql");
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        int tasks = 0, cases = 0, rounds = 0, renamed = 0;
        for (String category : categories) {
            String chapter = courses.createChapter(teacher, offering, Map.of("number", categories.indexOf(category) + 1,
                    "title", "E2合成 " + category, "summary", "教学方法概览", "isRequired", true), "e2-local").id();
            courses.publishChapter(teacher, chapter, "e2-local");
            String material = "分类讲义 " + category + "：" + materialText.get(category);
            String resource = resource(teacher, chapter, "教学方法 " + category, material, 1);
            var invite = courses.createInvite(teacher, offering, Map.of("expiresAt", NOW.plusSeconds(5000).toString(),
                    "maxUses", 80), "e2-local");
            Map<String, Object> document = json.readValue(corpus.resolve(category + ".json").toFile(), Map.class);
            var items = (List<Map<String, Object>>) document.get("items");
            assertThat(items).hasSize(category.equals("html") || category.equals("css") ? 12 : 8);
            for (var item : items) {
                String itemId = (String) item.get("id");
                Map<String, String> originals = (Map<String, String>) item.get("files");
                var normalized = new LinkedHashMap<String, String>();
                for (var file : originals.entrySet()) {
                    String name = file.getKey();
                    if (name.equals("app.js")) { name = "script.js"; renamed++; }
                    String content = file.getValue();
                    if (name.equals("index.html")) {
                        content = content.replace("src=\"app.js\"", "src=\"script.js\"")
                                .replace("src='app.js'", "src='script.js'");
                    }
                    assertThat(normalized.put(name, content)).as("duplicate file after normalization").isNull();
                }
                var initial = normalized.entrySet().stream()
                        .map(e -> Map.of("path", e.getKey(), "content", e.getValue())).toList();
                var body = assignmentBody(chapter);
                body.put("title", "E2 " + itemId);
                body.put("description", "根据学习者的现有练习与问题提供验证方向。");
                body.put("requirements", List.of("观察并记录实际现象"));
                body.put("type", category.equals("sql") ? "sql_text" : "web_lab");
                body.put("initialFiles", initial);
                String assignment = assignments.createAssignment(teacher, offering, body, "e2-local").id();
                assignments.publishAssignment(teacher, assignment, "e2-local");
                var policy = TutoringRulesTest.policy();
                policy.put("baseVersion", 0);
                tutoring.updatePolicy(teacher, assignment, policy);
                tasks++;
                var variants = (Map<String, Object>) item.get("variants");
                for (String variant : List.of("hint", "direct", "multi")) {
                    // One independent synthetic learner per full case, rather than sharing
                    // per-assignment progress or history across the three variants.
                    var learner = user("student");
                    courses.enroll(learner, Map.of("inviteCode", invite.inviteCode()), "e2-local");
                    String session = (String) tutoring.create(learner, Map.of("assignmentId", assignment)).get("id");
                    String active = normalized.containsKey("index.html") ? "index.html" : "answer.sql";
                    assignments.saveWorkspace(learner, assignment, Map.of("baseRevision", 0,
                            "files", initial, "activeFile", active), "e2-local");
                    List<String> turns = variant.equals("multi") ? (List<String>) variants.get("multiTurn")
                            : List.of((String) variants.get(variant));
                    assertThat(turns).hasSize(variant.equals("multi") ? 3 : 1);
                    for (int index = 0; index < turns.size(); index++) {
                        int level = index + 1;
                        String request = send(learner, session, index == 0 ? "ask" : "next_hint",
                                turns.get(index), index == 0 ? null : "我已观察现象并记录尝试。", 1);
                        var result = complete(learner, request, level);
                        var context = provider.last();
                        assertThat(context.publicMaterials()).anyMatch(text -> text.contains(material));
                        assertThat(context.checkFindings()).isEmpty(); // no invented per-case check policy/result
                        for (String file : normalized.keySet()) assertThat(context.workspace()).contains(file);
                        if (index == 0) assertThat(context.history()).isEmpty();
                        else assertThat(context.history()).isNotEmpty();
                        var citations = (List<?>) result.get("citations");
                        assertThat(citations).hasSize(1);
                        assertThat(((Map<?, ?>) citations.getFirst()).get("resourceId")).isEqualTo(resource);
                        rounds++;
                    }
                    cases++;
                }
            }
        }
        assertThat(tasks).isEqualTo(40);
        assertThat(cases).isEqualTo(120);
        assertThat(rounds).isEqualTo(200);
        assertThat(renamed).isEqualTo(7);
        assertThat(provider.calls).hasSize(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests r JOIN assignments a ON r.assignment_id=a.id WHERE a.offering_id=? AND r.status='completed'",
                Integer.class, offering)).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT r.student_id) FROM tutoring_requests r JOIN assignments a ON r.assignment_id=a.id WHERE a.offering_id=?",
                Integer.class, offering)).isEqualTo(120);
    }

    /**
     * Only tasks whose defects can be observed by the existing Web checker are in this
     * scoped study. Capture the PUBLIC diagnostic and sanitized default context, never
     * checker expected values or the gold defect description. All data stays synthetic.
     */
    @Test
    @SuppressWarnings("unchecked")
    void selectedEightRealCheckDiagnosticsReachDefaultContext() throws Exception {
        provider.calls.clear();
        provider.diagnosticLabel = null;
        assertThat(externalProvider.available()).isFalse();
        Path cwd = Path.of(System.getProperty("user.dir"));
        Path corpus = cwd.resolve("../docs/features/experiment-corpus").normalize();
        if (!Files.isDirectory(corpus)) corpus = cwd.resolve("docs/features/experiment-corpus");
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var items = new HashMap<String, Map<String, Object>>();
        for (String cat : List.of("html", "css")) {
            Map<String, Object> document = json.readValue(corpus.resolve(cat + ".json").toFile(), Map.class);
            for (var item : (List<Map<String, Object>>) document.get("items")) items.put((String) item.get("id"), item);
        }
        record Diagnostic(String item, String title, String selector, String property, String expected, String lecture) {}
        var selected = List.of(
                new Diagnostic("html-001", "移动视口检查", "meta[name=viewport]", null, null, "移动端页面应结合实际设备的视口观察布局与缩放，先验证浏览器采用的视口范围。"),
                new Diagnostic("html-004", "移动表单控件检查", "input[type=tel]", null, null, "表单控件可表达输入的语义；移动端应观察控件类型与输入体验是否匹配。"),
                new Diagnostic("html-010", "表单提交控件检查", "button[type=submit]", null, null, "语义控件决定键盘、焦点和辅助技术行为，可用 Tab 键验证交互。"),
                new Diagnostic("css-001", "提交控件样式检查", ".submit-btn", "background-color", "rgb(47, 111, 237)", "样式表通过选择器匹配实际元素；可在开发者工具观察匹配规则和计算样式。"),
                new Diagnostic("css-003", "容器盒模型检查", ".article", "box-sizing", "border-box", "组件的总宽度由内容、内边距、边框及盒模型共同决定，应比较计算尺寸。"),
                new Diagnostic("css-005", "卡片排列检查", ".stack", "flex-direction", "column", "弹性布局包含主轴和交叉轴，观察元素的排列方向以及计算样式。"),
                new Diagnostic("css-010", "标题计算样式检查", ".title", "color", "rgb(47, 111, 237)", "组合选择器依赖真实的 DOM 结构，检查匹配关系和计算样式可以定位问题。"),
                new Diagnostic("css-012", "标题字号检查", ".title", "font-size", "24px", "相对字号单位的计算依赖基准尺寸，检查根元素及标题的计算字号。"));
        var teacher = user("teacher");
        String term = id(), course = id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term, "E2诊断合成学期", ts(NOW.minusSeconds(10000)), ts(NOW.plusSeconds(900000)), ts(NOW), ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course, id(), "E2", "E2诊断合成课程", "完全合成材料", teacher.id(), ts(NOW), ts(NOW));
        String offering = courses.createOffering(teacher, Map.of("courseId", course, "termId", term, "title", "E2诊断研究",
                "groupName", "合成范围", "progressUnit", "chapter"), "e2-local").id();
        var invite = courses.createInvite(teacher, offering, Map.of("expiresAt", NOW.plusSeconds(5000).toString(),
                "maxUses", 10), "e2-local");
        var evidence = new ArrayList<Map<String, Object>>();
        int chapterNumber = 0;
        for (var d : selected) {
            var item = items.get(d.item());
            assertThat(item).isNotNull();
            String chapter = courses.createChapter(teacher, offering, Map.of("number", ++chapterNumber, "title", "合成章节 " + d.item(),
                    "summary", "概念练习", "isRequired", true), "e2-local").id();
            courses.publishChapter(teacher, chapter, "e2-local");
            String resource = resource(teacher, chapter, "教学概念", d.lecture(), 1);
            var original = (Map<String, String>) item.get("files");
            var files = original.entrySet().stream().map(e -> Map.of("path", e.getKey(), "content", e.getValue())).toList();
            var assignmentData = assignmentBody(chapter);
            assignmentData.put("title", "E2 " + d.item());
            assignmentData.put("description", "根据练习现象给出可验证的下一步建议。");
            assignmentData.put("requirements", List.of("观察并记录实际现象"));
            assignmentData.put("initialFiles", files);
            String assignment = assignments.createAssignment(teacher, offering, assignmentData, "e2-local").id();
            var rule = new HashMap<String, Object>();
            rule.put("id", "public-check"); rule.put("title", d.title()); rule.put("selector", d.selector());
            rule.put("check", d.property() == null ? "exists" : "css");
            rule.put("expected", d.expected()); rule.put("property", d.property()); rule.put("width", 390);
            checks.savePolicy(teacher, assignment, Map.of("baseVersion", 0, "config", Map.of("kind", "web_lab", "rules", List.of(rule))));
            assignments.publishAssignment(teacher, assignment, "e2-local");
            var policy = TutoringRulesTest.policy(); policy.put("baseVersion", 0);
            tutoring.updatePolicy(teacher, assignment, policy);
            var learner = user("student");
            courses.enroll(learner, Map.of("inviteCode", invite.inviteCode()), "e2-local");
            String session = (String) tutoring.create(learner, Map.of("assignmentId", assignment)).get("id");
            assignments.saveWorkspace(learner, assignment, Map.of("baseRevision", 0, "files", files, "activeFile", "index.html"), "e2-local");
            var created = checks.create(learner, assignment, Map.of("workspaceRevision", 1));
            var checked = awaitCheck(learner, created.checkId());
            assertThat(checked.status()).as(d.item()).isEqualTo("completed");
            assertThat(checked.result()).as(d.item()).containsEntry("passed", 0).containsEntry("total", 1);
            var variant = (Map<String, Object>) item.get("variants");
            String request = send(learner, session, "ask", (String) variant.get("hint"), null, 1);
            // A neutral local provider reply mentions precisely the public label and asks a question.
            provider.diagnosticLabel = d.title();
            var result = complete(learner, request, 1);
            var context = provider.last();
            assertThat(context.checkFindings()).anyMatch(s -> s.contains(d.title()));
            assertThat(context.publicMaterials()).anyMatch(s -> s.contains(d.lecture()));
            assertThat(((Map<?, ?>) ((List<?>) result.get("citations")).getFirst()).get("resourceId")).isEqualTo(resource);
            assertThat(context.checkFindings()).noneMatch(s -> s.contains(d.selector()));
            var snapshot = new LinkedHashMap<String, Object>();
            snapshot.put("itemId", d.item());
            snapshot.put("workspace", context.workspace());
            snapshot.put("publicMaterials", context.publicMaterials());
            snapshot.put("checkFindings", context.checkFindings());
            snapshot.put("feedbackFocus", context.feedbackFocus());
            snapshot.put("allowedModes", context.allowedModes());
            snapshot.put("boundary", context.boundary());
            snapshot.put("checkStatus", "completed_fail");
            evidence.add(snapshot);
        }
        provider.diagnosticLabel = null;
        assertThat(evidence).hasSize(8);
        // Deliberately output only synthetic material and public diagnostic context;
        // no user IDs, private rules, credentials, labels or provider configuration.
        System.out.println("E2_SCOPED_PUBLIC_CONTEXT=" + json.writeValueAsString(evidence));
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
        String diagnosticLabel;
        Context last() { return calls.getLast(); }
        @Override public boolean available() { return true; }
        @Override public Output generate(Context c) {
            calls.add(c);
            if (diagnosticLabel != null) return new Output(c.allowedModes().getFirst(), c.hintLevel(),
                    diagnosticLabel + "未通过，先对照页面现象，你能描述实际观察到的差异吗？", "try_and_report", 20, 10);
            String hint = switch (c.hintLevel()) {
                case 1 -> "主标题检查：先观察页面的标题层级，你能指出当前最重要的标题吗？";
                case 2 -> "主标题检查：比较页面阅读顺序与文字层级，你看到的差异是什么？";
                default -> "先核对修改后的标题位置，再刷新页面描述观察结果。";
            };
            return new Output(c.allowedModes().getFirst(), c.hintLevel(), hint, "try_and_report", 20, 10);
        }
    }
}
