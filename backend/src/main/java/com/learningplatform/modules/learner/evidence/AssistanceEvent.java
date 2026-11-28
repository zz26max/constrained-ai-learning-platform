package com.learningplatform.modules.learner.evidence;

import java.time.Instant;

/**
 * 已交付的辅导介入事件（只读）。
 *
 * <p>区别于"学生发起求助"：{@code help_requests.created_at} 只代表请求时间，
 * 不能证明学生已获得帮助。本类型只承载<b>已交付</b>的事件：
 * <ul>
 *   <li>教师回复：{@code help_replies.created_at}</li>
 *   <li>AI 辅导完成：{@code tutoring_requests.completed_at}（且 status='completed'）</li>
 * </ul>
 */
public record AssistanceEvent(
        String id,
        String kind,
        String studentId,
        String assignmentId,
        Integer workspaceRevision,
        Instant deliveredAt) {

    public static final String TEACHER_REPLY = "TEACHER_REPLY";
    public static final String AI_COMPLETED = "AI_COMPLETED";
}