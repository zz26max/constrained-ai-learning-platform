package com.learningplatform.modules.learner.evidence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * answer_evidence / help_replies / tutoring_requests 的只读访问。
 *
 * <p>只读、无副作用。所有查询都带 student + offering 约束，禁止跨学生/跨课程读取。
 * 保留原始 {@code outcome} 字符串，由上层判定是否可作为 BKT 观测。
 */
public class LearnerEvidenceRepository {

    private static final String EVIDENCE_SQL = """
            SELECT e.id, e.student_id, e.offering_id, e.knowledge_point_id, e.assignment_id,
                   e.workspace_revision, e.outcome, e.independence, e.independence_basis,
                   e.hint_level, e.evidence_quality, e.is_current, e.occurred_at, e.resolved_at,
                   c.created_at AS attempt_at
            FROM answer_evidence e
            LEFT JOIN assignment_checks c ON c.id = e.assignment_check_id
            WHERE e.student_id = ? AND e.offering_id = ? AND e.knowledge_point_id = ? AND e.is_current = 1
            ORDER BY e.occurred_at, e.id
            """;

    private static final String TEACHER_REPLY_SQL = """
            SELECT r.id, h.student_id, h.assignment_id, h.workspace_revision, r.created_at
            FROM help_replies r
            JOIN help_requests h ON h.id = r.help_request_id AND h.offering_id = r.offering_id
            WHERE h.student_id = ? AND h.assignment_id IN (%s)
            ORDER BY r.created_at, r.id
            """;

    private static final String AI_COMPLETED_SQL = """
            SELECT t.id, t.student_id, t.assignment_id, t.workspace_revision, t.completed_at
            FROM tutoring_requests t
            WHERE t.student_id = ? AND t.assignment_id IN (%s)
              AND t.status = 'completed' AND t.completed_at IS NOT NULL
            ORDER BY t.completed_at, t.id
            """;

    private static final String KP_OFFERING_SQL = """
            SELECT 1
            FROM assignment_knowledge_points akp
            JOIN assignments a ON a.id = akp.assignment_id
            WHERE akp.knowledge_point_id = ? AND a.offering_id = ?
            LIMIT 1
            """;

    private final DataSource dataSource;

    public LearnerEvidenceRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public boolean knowledgePointInOffering(String knowledgePointId, String offeringId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(KP_OFFERING_SQL)) {
            ps.setString(1, knowledgePointId);
            ps.setString(2, offeringId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("知识点归属查询失败", e);
        }
    }

    public List<EvidenceRecord> evidenceFor(String studentId, String offeringId, String knowledgePointId) {
        List<EvidenceRecord> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(EVIDENCE_SQL)) {
            ps.setString(1, studentId);
            ps.setString(2, offeringId);
            ps.setString(3, knowledgePointId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new EvidenceRecord(
                            rs.getString("id"),
                            rs.getString("student_id"),
                            rs.getString("offering_id"),
                            rs.getString("knowledge_point_id"),
                            rs.getString("assignment_id"),
                            rs.getInt("workspace_revision"),
                            rs.getString("outcome"),
                            rs.getString("independence"),
                            rs.getString("independence_basis"),
                            rs.getObject("hint_level") == null ? 0 : rs.getInt("hint_level"),
                            rs.getString("evidence_quality"),
                            rs.getInt("is_current") == 1,
                            toInstant(rs.getTimestamp("attempt_at")),
                            toInstant(rs.getTimestamp("occurred_at")),
                            toInstant(rs.getTimestamp("resolved_at"))));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("证据查询失败", e);
        }
        return out;
    }

    /** 已交付的辅导事件：教师回复 + AI 完成。 */
    public List<AssistanceEvent> assistanceFor(String studentId, List<String> assignmentIds) {
        if (assignmentIds == null || assignmentIds.isEmpty()) {
            return List.of();
        }
        String in = String.join(",", assignmentIds.stream().map(a -> "?").toList());
        List<AssistanceEvent> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(String.format(TEACHER_REPLY_SQL, in))) {
                ps.setString(1, studentId);
                bind(ps, assignmentIds);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new AssistanceEvent(rs.getString("id"), AssistanceEvent.TEACHER_REPLY,
                                rs.getString("student_id"), rs.getString("assignment_id"),
                                rs.getObject("workspace_revision") == null ? null : rs.getInt("workspace_revision"),
                                toInstant(rs.getTimestamp("created_at"))));
                    }
                }
            }
            try (PreparedStatement ps = c.prepareStatement(String.format(AI_COMPLETED_SQL, in))) {
                ps.setString(1, studentId);
                bind(ps, assignmentIds);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new AssistanceEvent(rs.getString("id"), AssistanceEvent.AI_COMPLETED,
                                rs.getString("student_id"), rs.getString("assignment_id"),
                                rs.getObject("workspace_revision") == null ? null : rs.getInt("workspace_revision"),
                                toInstant(rs.getTimestamp("completed_at"))));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("辅导事件查询失败", e);
        }
        return out;
    }

    private static void bind(PreparedStatement ps, List<String> ids) throws SQLException {
        for (int i = 0; i < ids.size(); i++) {
            ps.setString(i + 2, ids.get(i));
        }
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}