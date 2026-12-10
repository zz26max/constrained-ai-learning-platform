package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.tutoring.mapper.TutoringMapper;
import com.learningplatform.modules.tutoring.mapper.TutoringSql;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Both stores reserve against one user row in the same short transaction as enqueue. */
@Service
public class AiAdmission {
    private static final ZoneId DAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String GENERAL_CHARGED = """
            (status IN ('queued','running','completed','fallback') OR provider_call_count>0)
            AND COALESCE(error_code,'') NOT IN ('PROVIDER_UNAVAILABLE','PROVIDER_RESULT_UNKNOWN','INTERNAL_ERROR')
            """;
    private final JdbcTemplate jdbc;
    private final TutoringMapper legacy;
    private final int dailyUserLimit;
    private final int minuteLimit;

    public AiAdmission(JdbcTemplate jdbc, TutoringMapper legacy,
                       @Value("${AI_DAILY_USER_LIMIT:30}") int dailyUserLimit,
                       @Value("${AI_MINUTE_LIMIT:3}") int minuteLimit) {
        this.jdbc = jdbc;
        this.legacy = legacy;
        this.dailyUserLimit = dailyUserLimit;
        this.minuteLimit = minuteLimit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUser(String userId) {
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND status='active' FOR UPDATE", String.class, userId).isEmpty())
            throw CourseAccess.notFound();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void checkAssignment(String userId, String assignmentId, int scopeLimit, Instant now) {
        lockUser(userId);
        checkGlobal(userId, now);
        if (legacy.count(TutoringSql.COUNT_ASSIGNMENT_BUDGET, userId, assignmentId, day(now)) >= scopeLimit)
            throw daily();
    }

    /** Read-only daily probe for capability hints: no locks, no admission side effects, no minute window. */
    public boolean dailyExhausted(String userId, String assignmentId, int scopeLimit, Instant now) {
        var day = day(now);
        return legacy.count(TutoringSql.COUNT_ASSIGNMENT_BUDGET, userId, assignmentId, day) >= scopeLimit
                || (long) legacy.count(TutoringSql.COUNT_USER_BUDGET, userId, day) + generalCount(userId, day, null) >= dailyUserLimit;
    }

    /** Reserved for authorized general-scope enqueues, not a public authorization boundary. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkGeneral(String userId, String scopeKey, Instant now) {
        lockUser(userId);
        checkGlobal(userId, now);
        if (generalCount(userId, day(now), scopeKey) >= 12) throw daily();
    }

    /** All course pages in the same offering share one daily budget; their conversations remain separate. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void checkGeneralCourse(String userId,String offeringId,Instant now) {
        lockUser(userId);
        checkGlobal(userId,now);
        long count=jdbc.queryForObject("""
                SELECT COUNT(*) FROM ai_requests r JOIN ai_conversations c ON c.id=r.conversation_id
                WHERE r.owner_user_id=? AND r.created_at>=? AND c.scene='COURSE_LEARNING' AND c.offering_id=?
                AND (r.status IN ('queued','running','completed','fallback') OR r.provider_call_count>0)
                AND COALESCE(r.error_code,'') NOT IN ('PROVIDER_UNAVAILABLE','PROVIDER_RESULT_UNKNOWN','INTERNAL_ERROR')
                """,Long.class,userId,Timestamp.from(day(now)),offeringId);
        if (count>=12) throw daily();
    }

    private void checkGlobal(String userId, Instant now) {
        var minute = now.minusSeconds(60);
        if ((long) legacy.count(TutoringSql.COUNT_MINUTE_BUDGET, userId, minute)
                + generalCount(userId, minute, null) >= minuteLimit)
            throw new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                    "请求过于频繁，请等待约 1 分钟后再试。", Map.of("scope", "minute"), 60);
        var day = day(now);
        if ((long) legacy.count(TutoringSql.COUNT_USER_BUDGET, userId, day)
                + generalCount(userId, day, null) >= dailyUserLimit) throw daily();
    }

    private long generalCount(String userId, Instant since, String scopeKey) {
        String sql = "SELECT COUNT(*) FROM ai_requests WHERE owner_user_id=? AND created_at>=? AND " + GENERAL_CHARGED;
        if (scopeKey == null) return jdbc.queryForObject(sql, Long.class, userId, Timestamp.from(since));
        return jdbc.queryForObject(sql + " AND scope_key=?", Long.class, userId, Timestamp.from(since), scopeKey);
    }

    private static Instant day(Instant now) {
        return now.atZone(DAY_ZONE).toLocalDate().atStartOfDay(DAY_ZONE).toInstant();
    }

    private static BusinessException daily() {
        return new BusinessException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "今日辅导额度已用完，请明天再试或向教师求助。", Map.of("scope", "daily"), 3600);
    }
}
