package com.learningplatform.modules.checks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 判题规则集合的内容哈希。
 *
 * <p>唯一权威定义见《阶段1a-规则哈希规范》。本类只做两件事：</p>
 * <ol>
 *   <li>把 {@code assignment_check_policies.config} 规范化成确定的 JSON 文本</li>
 *   <li>对 UTF-8 字节取 SHA-256，返回小写十六进制</li>
 * </ol>
 *
 * <p><b>为什么不用版本号</b>：{@code assignment_check_policies} 每作业只有一行，
 * {@code ON DUPLICATE KEY UPDATE} 会原地改版本与配置（V20 就改过一次）。
 * 只有内容哈希能回答"两次判题用的是不是同一套规则"。</p>
 *
 * <p><b>为什么排除 {@code title}</b>：它只影响展示，不影响 pass/fail；
 * 纳入哈希会产生无意义的"规则变更"告警。</p>
 */
public final class RuleSetHash {

    private RuleSetHash() {}

    /**
     * 计算规则集哈希。
     *
     * @param config 判题政策配置；{@code null} 或空时返回 {@code null}（由调用方决定如何处理）
     */
    public static String of(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return null;
        }
        String canonical = canonicalJson(config);
        return sha256Hex(canonical);
    }

    /** 规范化 JSON 文本（供测试直接断言，避免只断言哈希而看不出差异）。 */
    public static String canonicalJson(Map<String, Object> config) {
        Object kind = config.get("kind");
        if ("web_lab".equals(kind)) {
            return webCanonical(config);
        }
        if ("sql_text".equals(kind)) {
            return sqlCanonical(config);
        }
        throw new IllegalArgumentException("未知的判题类型：" + kind);
    }

    // ------------------------------------------------------------------
    // web_lab：{"kind":"web_lab","rules":[{6 键}, ...]}
    // ------------------------------------------------------------------

    private static String webCanonical(Map<String, Object> config) {
        Object raw = config.get("rules");
        if (!(raw instanceof List<?> rules) || rules.isEmpty()) {
            throw new IllegalArgumentException("web_lab 缺少 rules");
        }
        List<Map<?, ?>> ordered = new ArrayList<>(rules.size());
        for (Object item : rules) {
            if (!(item instanceof Map<?, ?> rule)) {
                throw new IllegalArgumentException("规则不是对象");
            }
            ordered.add(rule);
        }
        // 完整元组定序：id, check, selector, property, expected, width
        ordered.sort(Comparator
                .comparing((Map<?, ?> rule) -> text(rule.get("id")))
                .thenComparing(rule -> text(rule.get("check")))
                .thenComparing(rule -> text(rule.get("selector")))
                .thenComparing(rule -> text(rule.get("property")), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(rule -> text(rule.get("expected")), Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(rule -> integer(rule.get("width"))));

        StringBuilder out = new StringBuilder(160 + ordered.size() * 120);
        out.append("{\"kind\":\"web_lab\",\"rules\":[");
        for (int index = 0; index < ordered.size(); index++) {
            Map<?, ?> rule = ordered.get(index);
            if (index > 0) {
                out.append(',');
            }
            // 键按字典序：check, expected, id, property, selector, width
            out.append("{\"check\":").append(quoted(text(rule.get("check"))));
            out.append(",\"expected\":").append(nullableQuoted(rule.get("expected")));
            out.append(",\"id\":").append(quoted(text(rule.get("id"))));
            out.append(",\"property\":").append(nullableQuoted(rule.get("property")));
            out.append(",\"selector\":").append(quoted(text(rule.get("selector"))));
            out.append(",\"width\":").append(integer(rule.get("width")));
            out.append('}');
        }
        out.append("]}");
        return out.toString();
    }

    // ------------------------------------------------------------------
    // sql_text：{"expectedRows":[[..]],"kind":"sql_text","mode":..,"ordered":..,"seedSql":..,"verificationSql":..}
    // ------------------------------------------------------------------

    private static String sqlCanonical(Map<String, Object> config) {
        StringBuilder out = new StringBuilder(256);
        out.append("{\"expectedRows\":").append(rows(config.get("expectedRows")));
        out.append(",\"kind\":\"sql_text\"");
        out.append(",\"mode\":").append(nullableQuoted(config.get("mode")));
        out.append(",\"ordered\":").append(Boolean.TRUE.equals(config.get("ordered")));
        out.append(",\"seedSql\":").append(nullableQuoted(config.get("seedSql")));
        out.append(",\"verificationSql\":").append(nullableQuoted(config.get("verificationSql")));
        out.append('}');
        return out.toString();
    }

    private static String rows(Object raw) {
        if (!(raw instanceof List<?> rows)) {
            throw new IllegalArgumentException("expectedRows 不是数组");
        }
        StringBuilder out = new StringBuilder("[");
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            if (rowIndex > 0) {
                out.append(',');
            }
            Object row = rows.get(rowIndex);
            if (!(row instanceof List<?> cells)) {
                throw new IllegalArgumentException("expectedRows 的成员不是数组");
            }
            out.append('[');
            for (int cellIndex = 0; cellIndex < cells.size(); cellIndex++) {
                if (cellIndex > 0) {
                    out.append(',');
                }
                out.append(nullableQuoted(cells.get(cellIndex)));
            }
            out.append(']');
        }
        return out.append(']').toString();
    }

    // ------------------------------------------------------------------
    // 基础
    // ------------------------------------------------------------------

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 不可用", failure);
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int integer(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            return Integer.parseInt(text.trim());
        }
        throw new IllegalArgumentException("期望整数，实际：" + value);
    }

    /** {@code null} 与 {@code ""} 必须可区分：前者输出 null，后者输出 ""。 */
    private static String nullableQuoted(Object value) {
        return value == null ? "null" : quoted(String.valueOf(value));
    }

    private static String quoted(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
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
        return out.append('"').toString();
    }
}
