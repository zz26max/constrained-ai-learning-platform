package com.learningplatform.modules.analytics;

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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 判题结果 × 辅导介入 3×3 矩阵的汇总口径验收（T4-C）。
 *
 * <p>只连临时容器、不启动 Spring 上下文（与 {@code AnswerEvidenceMigrationIT} 同风格），
 * 因此不受应用启动期 Flyway 连接波动影响。</p>
 *
 * <p>核心不变量：</p>
 * <ol>
 *   <li>九格之和**恒等于** {@code total}：按证据行计数，一条证据只入一格</li>
 *   <li>{@code unresolvedCount} **不参与**矩阵求和，且必为 {@code unknown} 列的子集
 *       （{@code ck_answer_evidence_provisional} 保证 {@code resolved=0 ⇒ independence='unknown'}）</li>
 *   <li>汇总与列表**同源**：知识点筛选生效，分页不影响汇总</li>
 *   <li>零数据返回全 0，不允许 {@code null}</li>
 * </ol>
 */
@Testcontainers
class AnswerEvidenceSummaryIT {

    private static final String OFFERING = "00000000-0000-4000-8000-000000000210";
    private static final String A610 = "00000000-0000-4000-8000-000000000610";
    private static final String A611 = "00000000-0000-4000-8000-000000000611";
    private static final String A612 = "00000000-0000-4000-8000-000000000612";
    private static final String KP510 = "00000000-0000-4000-8000-000000000510";
    private static final String KP511 = "00000000-0000-4000-8000-000000000511";
    private static final String KP512 = "00000000-0000-4000-8000-000000000512";

    private static final String COLUMNS = """
            id,student_id,offering_id,assignment_id,knowledge_point_id,submission_id,assignment_check_id,\
            workspace_revision,policy_version,checker_version,rule_set_hash,total_rules,failed_rules,\
            failed_rule_ids,outcome,error_class,independence,initial_independence,independence_basis,\
            independence_resolved,resolved_at,hint_level,evidence_quality,is_current,occurred_at""";

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("answer_evidence_summary")
            .withUsername("sum_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00");

    private static JdbcTemplate jdbc;
    private static AnswerEvidenceStore store;

    private String studentA;
    private String studentB;

    @BeforeAll
    static void migrate() {
        var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        store = new AnswerEvidenceStore(jdbc, JsonMapper.builder().build());
    }

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM answer_evidence");
        studentA = seedStudent("sum.a");
        studentB = seedStudent("sum.b");
        seedAllNineCells(studentA);
    }

    private String seedStudent(String username) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at)
                VALUES(?,?,'汇总学生','TEST_ONLY',JSON_ARRAY('student'),'active',UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, id, username + "." + id.substring(0, 8));
        jdbc.update("""
                INSERT INTO offering_members(id,offering_id,user_id,role,status,joined_at,created_at,updated_at)
                VALUES(?,?,?,'student','active',UTC_TIMESTAMP(),UTC_TIMESTAMP(),UTC_TIMESTAMP())
                """, UUID.randomUUID().toString(), OFFERING, id);
        return id;
    }

    /** 九条证据，恰好覆盖 3×3 每一格一次。 */
    private void seedAllNineCells(String studentId) {
        // outcome, independence, resolved, hint, basis, quality, errorClass, assignment, kp
        Object[][] rows = {
                {"correct", "unassisted", 1, "0", "no_hint_policy_enabled_at_submit", "valid_unassisted", "NULL", A610, KP510},
                {"correct", "hinted", 1, "2", "tutoring_hint_before_submit", "hinted_correct", "NULL", A612, KP510},
                // 这一条同时是 unresolved：resolved=0 ⇒ unknown（由 DB CHECK 强制）
                {"correct", "unknown", 0, "NULL", "no_submission_pending", "unknown_independence", "NULL", A611, KP510},
                {"wrong", "unassisted", 1, "0", "no_hint_policy_enabled_at_submit", "valid_unassisted", "MISSING_ELEMENT", A610, KP511},
                {"wrong", "assisted", 1, "NULL", "help_reply_before_submit", "assisted_wrong", "UNKNOWN", A612, KP511},
                {"wrong", "unknown", 1, "NULL", "policy_unavailable", "unknown_independence", "UNKNOWN", A611, KP511},
                {"not_applicable", "unassisted", 1, "0", "no_hint_policy_enabled_at_submit", "invalid_execution", "EXECUTION_TIMEOUT", A610, KP512},
                {"not_applicable", "hinted", 1, "1", "tutoring_hint_before_submit", "invalid_execution", "RESOURCE_LIMIT", A612, KP512},
                {"not_applicable", "unknown", 1, "NULL", "policy_disabled_at_submit", "invalid_execution", "RUNNER_UNAVAILABLE", A611, KP512},
        };
        int n = 0;
        for (Object[] r : rows) {
            n++;
            insert(studentId, n, (String) r[0], (String) r[1], (Integer) r[2], (String) r[3],
                    (String) r[4], (String) r[5], (String) r[6], (String) r[7], (String) r[8]);
        }
    }

    private void insert(String studentId, int n, String outcome, String independence, int resolved,
                        String hint, String basis, String quality, String errorClass,
                        String assignmentId, String kp) {
        int failedRules = "correct".equals(outcome) ? 0 : 1;
        String sql = "INSERT INTO answer_evidence(" + COLUMNS + ") VALUES("
                + "'" + uuid("e", n) + "',"          // id
                + "'" + studentId + "',"
                + "'" + OFFERING + "',"
                + "'" + assignmentId + "',"
                + "'" + kp + "',"
                + "NULL,"                             // submission_id
                + "'" + uuid("c", n) + "',"
                + "1,1,'course-check-v1',REPEAT('a',64),3," + failedRules + ",JSON_ARRAY(),"
                + "'" + outcome + "'," + ("NULL".equals(errorClass) ? "NULL" : "'" + errorClass + "'") + ","
                + "'" + independence + "','" + independence + "','" + basis + "'," + resolved + ","
                + (resolved == 1 ? "UTC_TIMESTAMP()" : "NULL") + ","
                + hint + ",'" + quality + "',1,UTC_TIMESTAMP() - INTERVAL " + n + " MINUTE)";
        jdbc.update(sql);
    }

    private static String uuid(String prefix, int n) {
        return prefix + "0000000-0000-4000-8000-" + String.format("%012d", n);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> matrixOf(Map<String, Object> summary) {
        return (Map<String, Object>) summary.get("matrix");
    }

    private static int intOf(Map<String, Object> map, String key) {
        Object value = map == null ? null : map.get(key);
        assertThat(value).as("字段 %s 不得为 null", key).isNotNull();
        return ((Number) value).intValue();
    }

    private static int nineSum(Map<String, Object> matrix) {
        return AnswerEvidenceStore.MATRIX_KEYS.stream().mapToInt(key -> intOf(matrix, key)).sum();
    }

    // ------------------------------------------------------------------
    // 九格逐格验证
    // ------------------------------------------------------------------

    @Test
    @DisplayName("九格逐格正确：3×3 每个组合各计 1")
    void allNineCellsAreCountedExactlyOnce() {
        Map<String, Object> m = matrixOf(store.summaryForStudent(studentA, null));

        assertThat(intOf(m, "passedUnobserved")).isEqualTo(1);
        assertThat(intOf(m, "passedObserved")).isEqualTo(1);
        assertThat(intOf(m, "passedUnknown")).isEqualTo(1);
        assertThat(intOf(m, "failedUnobserved")).isEqualTo(1);
        assertThat(intOf(m, "failedObserved")).isEqualTo(1);
        assertThat(intOf(m, "failedUnknown")).isEqualTo(1);
        assertThat(intOf(m, "invalidUnobserved")).isEqualTo(1);
        assertThat(intOf(m, "invalidObserved")).isEqualTo(1);
        assertThat(intOf(m, "invalidUnknown")).isEqualTo(1);
        assertThat(intOf(m, "total")).isEqualTo(9);
    }

    @Test
    @DisplayName("「有提示且未通过」进入 failedObserved（此前的统计缺口）")
    void hintedWrongLandsInFailedObserved() {
        jdbc.update("INSERT INTO answer_evidence(" + COLUMNS + ") VALUES("
                + "'" + uuid("f", 1) + "','" + studentA + "','" + OFFERING + "','" + A610 + "',"
                + "'" + "00000000-0000-4000-8000-000000000521" + "',NULL,'" + uuid("d", 1) + "',"
                + "1,1,'course-check-v1',REPEAT('b',64),2,1,JSON_ARRAY('viewport'),"
                + "'wrong','MISSING_ELEMENT','hinted','hinted','tutoring_hint_before_submit',1,UTC_TIMESTAMP(),2,"
                + "'hinted_wrong',1,UTC_TIMESTAMP() - INTERVAL 30 MINUTE)");

        Map<String, Object> m = matrixOf(store.summaryForStudent(studentA, null));
        assertThat(intOf(m, "failedObserved")).as("格5 应变为 2").isEqualTo(2);
        assertThat(intOf(m, "total")).isEqualTo(10);
        assertThat(nineSum(m)).isEqualTo(10);
    }

    // ------------------------------------------------------------------
    // 完整性恒等式
    // ------------------------------------------------------------------

    @Test
    @DisplayName("九格之和恒等于 total，且与列表/计数同源")
    void nineCellsSumEqualsTotal() {
        Map<String, Object> m = matrixOf(store.summaryForStudent(studentA, null));

        assertThat(nineSum(m)).isEqualTo(intOf(m, "total"));
        assertThat(intOf(m, "total")).isEqualTo(9);
        assertThat(store.countForStudent(studentA, null)).isEqualTo(intOf(m, "total"));
        assertThat(store.listForStudent(studentA, null, 0, 100)).hasSize(intOf(m, "total"));
    }

    @Test
    @DisplayName("unresolvedCount 不参与求和，且是 unknown 列的子集")
    void unresolvedIsSubsetOfUnknownColumn() {
        Map<String, Object> summary = store.summaryForStudent(studentA, null);
        Map<String, Object> m = matrixOf(summary);

        int unresolved = ((Number) summary.get("unresolvedCount")).intValue();
        int unknownColumn = intOf(m, "passedUnknown") + intOf(m, "failedUnknown") + intOf(m, "invalidUnknown");

        assertThat(unresolved).isEqualTo(1);
        assertThat(unknownColumn).isEqualTo(3);
        assertThat(unresolved).isLessThanOrEqualTo(unknownColumn);
        // 九格仍然只含 total 条，未因 unresolved 被额外计入
        assertThat(nineSum(m)).isEqualTo(intOf(m, "total"));
    }

    @Test
    @DisplayName("resolved=0 的记录绝不出现在 observed / unobserved 列")
    void pendingNeverLandsInObservedOrUnobserved() {
        Integer pending = jdbc.queryForObject(
                "SELECT COUNT(*) FROM answer_evidence WHERE student_id=? AND independence_resolved=0",
                Integer.class, studentA);
        assertThat(pending).isEqualTo(1);
        assertThat(jdbc.queryForList(
                "SELECT independence FROM answer_evidence WHERE student_id=? AND independence_resolved=0",
                String.class, studentA)).containsExactly("unknown");

        Map<String, Object> m = matrixOf(store.summaryForStudent(studentA, null));
        // 三行各 1 条 → unobserved 列 3、observed 列 3；若待对账被误算进去会变成 4
        assertThat(intOf(m, "passedUnobserved") + intOf(m, "failedUnobserved") + intOf(m, "invalidUnobserved"))
                .isEqualTo(3);
        assertThat(intOf(m, "passedObserved") + intOf(m, "failedObserved") + intOf(m, "invalidObserved"))
                .isEqualTo(3);
    }

    // ------------------------------------------------------------------
    // 过滤 / 分页 / 隔离 / 零数据
    // ------------------------------------------------------------------

    @Test
    @DisplayName("知识点筛选同时作用于汇总与列表/计数（修 D-1）")
    void knowledgePointFilterAppliesToSummary() {
        Map<String, Object> all = matrixOf(store.summaryForStudent(studentA, null));
        Map<String, Object> filtered = matrixOf(store.summaryForStudent(studentA, KP510));

        assertThat(intOf(all, "total")).isEqualTo(9);
        assertThat(intOf(filtered, "total")).isEqualTo(3);
        assertThat(store.countForStudent(studentA, KP510)).isEqualTo(intOf(filtered, "total"));
        assertThat(store.listForStudent(studentA, KP510, 0, 100)).hasSize(3);

        assertThat(intOf(filtered, "passedUnobserved")).isEqualTo(1);
        assertThat(intOf(filtered, "passedObserved")).isEqualTo(1);
        assertThat(intOf(filtered, "passedUnknown")).isEqualTo(1);
        assertThat(intOf(filtered, "failedUnobserved")).isZero();
        assertThat(nineSum(filtered)).isEqualTo(3);
    }

    @Test
    @DisplayName("分页不影响汇总：不同 offset 下 summary 完全一致")
    void paginationDoesNotChangeSummary() {
        Map<String, Object> before = store.summaryForStudent(studentA, null);
        List<Map<String, Object>> page1 = store.listForStudent(studentA, null, 0, 4);
        List<Map<String, Object>> page2 = store.listForStudent(studentA, null, 4, 4);
        Map<String, Object> after = store.summaryForStudent(studentA, null);

        assertThat(page1).hasSize(4);
        assertThat(page2).hasSize(4);
        assertThat(after).isEqualTo(before);
        assertThat(matrixOf(after)).isEqualTo(matrixOf(before));
        assertThat(intOf(matrixOf(after), "total")).isEqualTo(9);
    }

    @Test
    @DisplayName("学生 A / B 数据隔离")
    void studentsAreIsolated() {
        jdbc.update("INSERT INTO answer_evidence(" + COLUMNS + ") VALUES("
                + "'" + uuid("a", 1) + "','" + studentB + "','" + OFFERING + "','" + A610 + "',"
                + "'" + KP510 + "',NULL,'" + uuid("b", 1) + "',"
                + "1,1,'course-check-v1',REPEAT('c',64),1,0,JSON_ARRAY(),"
                + "'correct',NULL,'unassisted','unassisted','no_hint_policy_enabled_at_submit',1,UTC_TIMESTAMP(),0,"
                + "'valid_unassisted',1,UTC_TIMESTAMP())");

        Map<String, Object> a = matrixOf(store.summaryForStudent(studentA, null));
        Map<String, Object> b = matrixOf(store.summaryForStudent(studentB, null));

        assertThat(intOf(a, "total")).isEqualTo(9);
        assertThat(intOf(b, "total")).isEqualTo(1);
        assertThat(intOf(b, "passedUnobserved")).isEqualTo(1);
        assertThat(intOf(b, "failedObserved")).isZero();
        assertThat(intOf(b, "invalidUnknown")).isZero();
    }

    @Test
    @DisplayName("旧汇总字段仍与矩阵兼容（deprecated 但未删除）")
    void legacyFieldsRemainCompatibleWithMatrix() {
        Map<String, Object> summary = store.summaryForStudent(studentA, null);
        Map<String, Object> m = matrixOf(summary);

        // 兼容字段必须继续存在且可解释，否则老调用方会静默拿到 undefined
        assertThat(summary).containsKeys("unassistedCorrect", "unassistedWrong",
                "hintedCorrect", "unknownIndependenceCount", "unresolvedCount");

        assertThat(((Number) summary.get("unassistedCorrect")).intValue())
                .isEqualTo(intOf(m, "passedUnobserved"));
        assertThat(((Number) summary.get("unassistedWrong")).intValue())
                .isEqualTo(intOf(m, "failedUnobserved"));
        assertThat(((Number) summary.get("hintedCorrect")).intValue())
                .as("hintedCorrect 只是 passedObserved 的子集（不含 assisted）")
                .isLessThanOrEqualTo(intOf(m, "passedObserved"));
        assertThat(((Number) summary.get("unknownIndependenceCount")).intValue())
                .isEqualTo(intOf(m, "passedUnknown") + intOf(m, "failedUnknown") + intOf(m, "invalidUnknown"));
    }

    @Test
    @DisplayName("零数据：九格与 total 全为 0，且不得为 null")
    void zeroDataReturnsZerosNotNull() {
        Map<String, Object> summary = store.summaryForStudent(studentB, null);
        Map<String, Object> m = matrixOf(summary);

        for (String key : AnswerEvidenceStore.MATRIX_KEYS) {
            // 注意：COALESCE(SUM(...),0) 返回 DECIMAL、COUNT(*) 返回 BIGINT，
            // 因此统一按 Number 转 int 比较，不能直接与 Integer 0 做 equals。
            assertThat(intOf(m, key)).as("矩阵字段 %s 必须为 0 且不为 null", key).isZero();
        }
        assertThat(intOf(m, "total")).isZero();
        assertThat(((Number) summary.get("unresolvedCount")).intValue()).isZero();
        // 兼容字段同样不得为 null
        assertThat(((Number) summary.get("unassistedCorrect")).intValue()).isZero();
        assertThat(((Number) summary.get("unknownIndependenceCount")).intValue()).isZero();

        assertThat(store.listForStudent(studentB, null, 0, 20)).isEmpty();
        assertThat(store.countForStudent(studentB, null)).isZero();
    }
}
