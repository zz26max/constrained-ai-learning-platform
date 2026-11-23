package com.learningplatform.modules.checks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 规则哈希的固定测试向量（《阶段1a-规则哈希规范》§4 的 V1–V7）。
 *
 * <p>两侧都必须断言：<b>不变</b>（换序、`title`）与<b>敏感</b>（`null`/`""`、重复项）。
 * 只测一侧会分别漏掉"改动未生效"和"顺序敏感"。</p>
 *
 * <p>期望值是权威常量，不得为了让实现通过而修改——若实现与它们不符，是实现错了。</p>
 */
class RuleSetHashTest {

    private static final String V1_HASH = "b54302a52d88c38bc4a8fb323813a638b4745c8f221b9dbcd7af22d22023a7f4";
    private static final String V3_HASH = "d6d908373f0a3b86f53a1417455f6c577a22bde5700c5796c7f94522b5458a11";
    private static final String V5_HASH = "0e5f0b2bbf718080996b0ae1d0d5152c6e4510b7d13e51f868671d5de6b6c335";
    private static final String V6_HASH = "7c1520addca2fb5b43d6b9dc48da4385200c09cfa120cf0c2fb4f4cf9d0ff39c";
    private static final String V7_HASH = "782e8ee16829d2d59097092706915744120f713b077f1f5502b11c8c2c0720ca";

    @Test
    @DisplayName("V1：三条 web 规则的基准哈希")
    void v1Baseline() {
        assertThat(RuleSetHash.of(web(v1Rules()))).isEqualTo(V1_HASH);
    }

    @Test
    @DisplayName("V2：输入顺序打乱后哈希不变")
    void v2OrderInsensitive() {
        List<Map<String, Object>> shuffled = new ArrayList<>(v1Rules());
        java.util.Collections.reverse(shuffled);
        assertThat(RuleSetHash.of(web(shuffled)))
                .as("规则顺序不影响判定语义，哈希必须相同")
                .isEqualTo(V1_HASH);
    }

    @Test
    @DisplayName("V4：title 改名不改变哈希")
    void v4TitleIrrelevant() {
        List<Map<String, Object>> rules = new ArrayList<>(v1Rules());
        rules.get(0).put("title", "改过的展示名");
        rules.get(1).put("title", "另一条展示名");
        assertThat(RuleSetHash.of(web(rules)))
                .as("title 只影响展示，不参与哈希")
                .isEqualTo(V1_HASH);
    }

    @Test
    @DisplayName("V3：重复 id 按完整元组定序，得到确定哈希")
    void v3DuplicateIdsAreDeterministic() {
        Map<String, Object> exists = rule("dup", "exists", "h1", null, null, 390);
        Map<String, Object> text = rule("dup", "text", "h1", null, "标题", 1440);

        String forward = RuleSetHash.of(web(List.of(exists, text)));
        String reverse = RuleSetHash.of(web(List.of(text, exists)));

        assertThat(forward).isEqualTo(V3_HASH);
        assertThat(reverse)
                .as("重复 id 时仍必须确定性排序（按 check 等后续字段）")
                .isEqualTo(forward);
    }

    @Test
    @DisplayName("V5：expected 由 null 改为空串后哈希改变")
    void v5NullDiffersFromEmptyString() {
        List<Map<String, Object>> rules = new ArrayList<>(v1Rules());
        rules.get(0).put("expected", "");
        assertThat(RuleSetHash.of(web(rules)))
                .as("null 与 \"\" 是不同的判定输入")
                .isEqualTo(V5_HASH)
                .isNotEqualTo(V1_HASH);
    }

    @Test
    @DisplayName("V6：复制一条完全相同的规则后哈希改变")
    void v6DuplicateRuleChangesHash() {
        List<Map<String, Object>> rules = new ArrayList<>(v1Rules());
        rules.add(0, rule("a-rule", "exists", "meta[name=viewport]", null, null, 390));
        assertThat(RuleSetHash.of(web(rules)))
                .as("1 条与 2 条相同规则是不同规则集")
                .isEqualTo(V6_HASH)
                .isNotEqualTo(V1_HASH);
    }

    @Test
    @DisplayName("V7：sql_text 的规范化哈希")
    void v7SqlCanonical() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("kind", "sql_text");
        config.put("mode", "query");
        config.put("seedSql", "CREATE TABLE t (id INT)");
        config.put("verificationSql", null);
        config.put("expectedRows", List.of(List.of("2")));
        config.put("ordered", false);
        assertThat(RuleSetHash.of(config)).isEqualTo(V7_HASH);
    }

    @Test
    @DisplayName("规范化文本可读，便于定位差异")
    void canonicalTextIsReadable() {
        assertThat(RuleSetHash.canonicalJson(web(v1Rules())))
                .isEqualTo("{\"kind\":\"web_lab\",\"rules\":["
                        + "{\"check\":\"exists\",\"expected\":null,\"id\":\"a-rule\",\"property\":null,"
                        + "\"selector\":\"meta[name=viewport]\",\"width\":390},"
                        + "{\"check\":\"text\",\"expected\":\"标题\",\"id\":\"b-rule\",\"property\":null,"
                        + "\"selector\":\"h1\",\"width\":1440},"
                        + "{\"check\":\"css\",\"expected\":\"red\",\"id\":\"c-rule\",\"property\":\"color\","
                        + "\"selector\":\".hint\",\"width\":1440}]}");
    }

    // ------------------------------------------------------------------
    // 向量构造
    // ------------------------------------------------------------------

    private static List<Map<String, Object>> v1Rules() {
        return List.of(
                rule("a-rule", "exists", "meta[name=viewport]", null, null, 390),
                rule("b-rule", "text", "h1", null, "标题", 1440),
                rule("c-rule", "css", ".hint", "color", "red", 1440));
    }

    private static Map<String, Object> rule(String id, String check, String selector,
                                            String property, String expected, int width) {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("id", id);
        rule.put("title", "展示名-" + id);
        rule.put("selector", selector);
        rule.put("check", check);
        rule.put("expected", expected);
        rule.put("property", property);
        rule.put("width", width);
        return rule;
    }

    private static Map<String, Object> web(List<Map<String, Object>> rules) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("kind", "web_lab");
        config.put("rules", rules);
        return config;
    }
}
