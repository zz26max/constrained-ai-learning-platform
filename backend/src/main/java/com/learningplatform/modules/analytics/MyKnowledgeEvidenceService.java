package com.learningplatform.modules.analytics;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;

/**
 * 学生本人的学习证据只读查询（T3）。
 *
 * <p>三条硬性约束：</p>
 * <ol>
 *   <li>只返回**当前登录学生**的数据；不接受任何"查别人"的参数</li>
 *   <li>**不返回概率**、不返回班级对比或排名</li>
 *   <li>不返回他人 `studentId`，响应里没有该字段</li>
 * </ol>
 */
@Service
public class MyKnowledgeEvidenceService {

    private final AnswerEvidenceStore store;
    private final CourseAccess access;

    public MyKnowledgeEvidenceService(AnswerEvidenceStore store, CourseAccess access) {
        this.store = store;
        this.access = access;
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> list(UserDTO user, String knowledgePointId, int page, int pageSize) {
        access.role(user, "student");
        AssignmentInput.page(page, pageSize);
        String normalized = (knowledgePointId == null || knowledgePointId.isBlank())
                ? null : AssignmentInput.uuid(knowledgePointId);
        List<Map<String, Object>> rows = store.listForStudent(user.id(), normalized,
                (page - 1) * pageSize, pageSize);
        var items = rows.stream().map(this::toItem).toList();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("summary", store.summaryForStudent(user.id(), normalized));
        body.put("page", page);
        body.put("pageSize", pageSize);
        body.put("total", store.countForStudent(user.id(), normalized));
        return body;
    }

    private Map<String, Object> toItem(Map<String, Object> row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("knowledgePointId", row.get("knowledge_point_id"));
        item.put("knowledgePointTitle", row.get("knowledge_point_title"));
        item.put("assignmentId", row.get("assignment_id"));
        item.put("assignmentTitle", row.get("assignment_title"));
        item.put("outcome", row.get("outcome"));
        item.put("independence", row.get("independence"));
        item.put("independenceBasis", row.get("independence_basis"));
        item.put("independenceResolved", number(row.get("independence_resolved")));
        item.put("evidenceQuality", row.get("evidence_quality"));
        item.put("failedRuleIds", ruleIds(row.get("failed_rule_ids")));
        item.put("errorClass", row.get("error_class"));
        item.put("workspaceRevision", number(row.get("workspace_revision")));
        item.put("occurredAt", occurredAt(row.get("occurred_at")));
        return item;
    }

    /** JSON 列 → 数组；契约声明为 string 数组，不能把驱动原始文本直接外发。 */
    private java.util.List<String> ruleIds(Object raw) {
        if (raw == null) {
            return java.util.List.of();
        }
        if (raw instanceof java.util.List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        try {
            java.util.List<?> parsed = store.readList(String.valueOf(raw));
            return parsed == null ? java.util.List.of()
                    : parsed.stream().map(String::valueOf).toList();
        } catch (RuntimeException malformed) {
            return java.util.List.of();
        }
    }

    /** DATETIME(6) 以 UTC 解释，输出契约要求的 Z 后缀 ISO-8601。 */
    private String occurredAt(Object raw) {
        if (raw instanceof java.time.LocalDateTime local) {
            return local.toInstant(java.time.ZoneOffset.UTC).toString();
        }
        if (raw instanceof java.time.Instant instant) {
            return instant.toString();
        }
        if (raw instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant().toString();
        }
        return raw == null ? null : String.valueOf(raw);
    }

    private static Integer number(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }
}
