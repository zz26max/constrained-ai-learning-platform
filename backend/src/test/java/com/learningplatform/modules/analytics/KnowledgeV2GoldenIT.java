package com.learningplatform.modules.analytics;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import com.learningplatform.modules.analytics.service.KnowledgeService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * knowledge-v2 Golden 基线：把 {@code KnowledgeService.analyze} 的输出冻结为可复现的 JSON 文件。
 *
 * <p><b>为什么需要它</b>：阶段 1a 引入了第二套证据表与读取路径。仅靠"同一次运行内前后对比"
 * 无法发现"一致性错误"（例如有人改了 {@code state()} 的阈值，前后自然一致地错）。本测试用
 * <b>事先冻结的预期输出</b>证明 knowledge-v2 的正式行为未被改变。</p>
 *
 * <p><b>基线来源</b>：必须在 {@code a6b7cf7} 的干净代码上生成
 * （{@code mvn -Dgolden.update=true ...}），生成后人工审查再提交。</p>
 *
 * <p><b>稳定性设计</b>：固定 {@link Clock}、固定数据集 UUID、规范化序列化
 * （对象键排序 / Instant 用 ISO-8601 / BigDecimal 去尾零）。</p>
 *
 * <p>命名为 {@code *IT} 是因为它需要 Testcontainers 的 MySQL；Surefire 阶段
 * （{@code mvn test}，不需要 Docker）不会执行它。</p>
 */
@SpringBootTest(properties = {
        "AI_WORKER_ENABLED=false",
        "checks.enabled=false"
})
@Import(KnowledgeV2GoldenIT.FixedClockConfiguration.class)
@Testcontainers
class KnowledgeV2GoldenIT {

    /** 基线时间基准：所有相对时间都相对它计算。 */
    private static final Instant AS_OF = Instant.parse("2026-11-23T00:00:00Z");

    private static final String OFFERING = "00000000-0000-4000-8000-000000000903";
    private static final String EMPTY_OFFERING = "00000000-0000-4000-8000-000000000904";
    private static final String STUDENT = "00000000-0000-4000-8000-000000000906";

    /** 场景 → 知识点 ID。s09/s10 不是知识点，单独处理。 */
    private static final Map<String, String> SCENARIO_POINTS = Map.of(
            "s01", "00000000-0000-4000-8000-000000000911",
            "s02", "00000000-0000-4000-8000-000000000912",
            "s03", "00000000-0000-4000-8000-000000000913",
            "s04", "00000000-0000-4000-8000-000000000914",
            "s05", "00000000-0000-4000-8000-000000000915",
            "s06", "00000000-0000-4000-8000-000000000916",
            "s07", "00000000-0000-4000-8000-000000000917",
            "s08", "00000000-0000-4000-8000-000000000918");

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("golden_knowledge_v2")
            .withUsername("golden_test")
            .withPassword(UUID.randomUUID().toString())
            .withCommand("--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00",
                    "--transaction-isolation=READ-COMMITTED");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {
        @Bean
        @Primary
        Clock goldenClock() {
            return Clock.fixed(AS_OF, ZoneOffset.UTC);
        }
    }

    @Autowired
    private KnowledgeService knowledge;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;

    private static boolean seeded;

    @BeforeAll
    static void resetSeedFlag() {
        seeded = false;
    }

    private void seedOnce() {
        if (seeded) {
            return;
        }
        // 显式 UTF-8：数据集含中文，不能依赖平台默认编码。
        var script = new org.springframework.core.io.support.EncodedResource(
                new ClassPathResource("golden/knowledge-v2/dataset.sql"), StandardCharsets.UTF_8);
        try (var connection = dataSource.getConnection()) {
            ScriptUtils.executeSqlScript(connection, script);
        } catch (Exception failure) {
            throw new IllegalStateException("加载 Golden 数据集失败", failure);
        }
        seeded = true;
    }

    @Test
    @DisplayName("knowledge-v2 输出与冻结基线逐字节一致（10 个场景 + 班级聚合）")
    void analyzeMatchesFrozenGoldenBaseline() throws IOException {
        seedOnce();

        var analysis = knowledge.analyze(STUDENT, OFFERING);
        Map<String, Object> canonical = new LinkedHashMap2();
        canonical.put("needsPracticeCount", analysis.needsPracticeCount());
        canonical.put("assessmentCount", analysis.assessments().size());

        // s01–s08：逐个知识点投影
        for (var entry : SCENARIO_POINTS.entrySet()) {
            canonical.put(entry.getKey(), assessmentOf(analysis.assessments(), entry.getValue()));
        }
        // s09：推荐（由同一批数据经候选排序得出）
        canonical.put("s09Recommendation", analysis.recommendation());

        // s10：无知识点的教学班
        var empty = knowledge.analyze(STUDENT, EMPTY_OFFERING);
        Map<String, Object> emptyView = new LinkedHashMap2();
        emptyView.put("needsPracticeCount", empty.needsPracticeCount());
        emptyView.put("assessmentCount", empty.assessments().size());
        emptyView.put("recommendation", empty.recommendation());
        canonical.put("s10EmptyOffering", emptyView);

        // 整体快照（防止遗漏新增字段带来的行为变化）
        canonical.put("fullAssessments", analysis.assessments());

        String actual = Json.canonical(canonical);
        writeOrCompare("knowledge-v2-baseline", actual);

        // 逐场景单独落盘，便于人工审查与定位
        for (var entry : SCENARIO_POINTS.entrySet()) {
            writeOrCompare(entry.getKey(), Json.canonical(assessmentOf(analysis.assessments(), entry.getValue())));
        }
        writeOrCompare("s09", Json.canonical(analysis.recommendation()));
        writeOrCompare("s10", Json.canonical(emptyView));
    }

    @SuppressWarnings("unchecked")
    private static Object assessmentOf(List<Object> assessments, String knowledgePointId) {
        for (Object candidate : assessments) {
            if (candidate instanceof Map<?, ?> map && knowledgePointId.equals(map.get("knowledgePointId"))) {
                return map;
            }
        }
        throw new AssertionError("基线数据缺少知识点：" + knowledgePointId);
    }

    /** 便于后续 put 的简单有序 Map 别名。 */
    private static final class LinkedHashMap2 extends java.util.LinkedHashMap<String, Object> {
        private static final long serialVersionUID = 1L;
    }

    // ------------------------------------------------------------------
    // 写入 / 比对
    // ------------------------------------------------------------------

    private void writeOrCompare(String name, String actual) throws IOException {
        Path directory = Path.of(System.getProperty("golden.dir", "src/test/resources/golden/knowledge-v2"));
        Files.createDirectories(directory);
        Path file = directory.resolve(name + ".expected.json");
        boolean updating = Boolean.getBoolean("golden.update");
        if (updating) {
            Files.writeString(file, actual + "\n", StandardCharsets.UTF_8);
            System.out.println("[golden] 已写入 " + file + "  sha256=" + sha256(actual));
            return;
        }
        assertThat(Files.exists(file))
                .as("缺少 Golden 基线文件：%s（应先在 a6b7cf7 上以 -Dgolden.update=true 生成）", file)
                .isTrue();
        String expected = Files.readString(file, StandardCharsets.UTF_8).stripTrailing();
        assertThat(actual)
                .as("knowledge-v2 输出与基线不一致：%s", file.getFileName())
                .isEqualTo(expected);
    }

    static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    // ------------------------------------------------------------------
    // 规范化 JSON（不依赖具体 Jackson 版本行为）
    // ------------------------------------------------------------------

    static final class Json {
        private Json() {}

        static String canonical(Object value) {
            StringBuilder out = new StringBuilder();
            write(value, out);
            return out.toString();
        }

        private static void write(Object value, StringBuilder out) {
            switch (value) {
                case null -> out.append("null");
                case Boolean bool -> out.append(bool);
                case String text -> quoted(text, out);
                case Instant instant -> quoted(instant.toString(), out);
                case BigDecimal decimal -> out.append(decimal.stripTrailingZeros().toPlainString());
                case Integer number -> out.append(number);
                case Long number -> out.append(number);
                case Short number -> out.append(number);
                case Byte number -> out.append(number);
                case Enum<?> constant -> quoted(constant.name(), out);
                case Map<?, ?> map -> object(map, out);
                case Collection<?> items -> array(items, out);
                case Object[] items -> array(List.of(items), out);
                default -> quoted(String.valueOf(value), out);
            }
        }

        private static void object(Map<?, ?> map, StringBuilder out) {
            var sorted = new TreeMap<String, Object>();
            map.forEach((key, value) -> sorted.put(String.valueOf(key), value));
            out.append('{');
            boolean first = true;
            for (var entry : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quoted(entry.getKey(), out);
                out.append(':');
                write(entry.getValue(), out);
            }
            out.append('}');
        }

        private static void array(Collection<?> items, StringBuilder out) {
            out.append('[');
            boolean first = true;
            for (Object item : new ArrayList<>(items)) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                write(item, out);
            }
            out.append(']');
        }

        private static void quoted(String text, StringBuilder out) {
            out.append('"');
            for (int index = 0; index < text.length(); index++) {
                char character = text.charAt(index);
                switch (character) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    default -> {
                        if (character < 0x20) {
                            out.append(String.format("\\u%04x", (int) character));
                        } else {
                            out.append(character);
                        }
                    }
                }
            }
            out.append('"');
        }
    }
}
