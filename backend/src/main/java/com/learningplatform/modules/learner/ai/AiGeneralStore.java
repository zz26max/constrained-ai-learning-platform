package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.courses.service.CourseAccess;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Internal general-store transaction boundary. GeneralAiAdapter supplies authorized scope,
 * policy, context, and delivery revalidation before opening a scene.
 */
@Service
public class AiGeneralStore {
    private final JdbcTemplate jdbc;
    private final AiAdmission admission;
    private final Clock clock;
    public AiGeneralStore(JdbcTemplate jdbc, AiAdmission admission, Clock clock) {
        this.jdbc = jdbc; this.admission = admission; this.clock = clock;
    }

    /** Resolved server-side objects; never bind a client request to this type. */
    public record Scope(AiScenario scene, String type, String offeringId, String chapterId, String resourceId, String feedbackId) {
        String key() {
            return switch (scene) {
                case STUDENT_CHAT -> "STUDENT_CHAT";
                case LEARNING_HOME -> "LEARNING_HOME";
                case COURSE_LEARNING -> switch (type) {
                    case "courseOffering" -> "COURSE_LEARNING:offering:" + offeringId;
                    case "courseChapter" -> "COURSE_LEARNING:chapter:" + offeringId + ":" + chapterId;
                    case "courseResource" -> "COURSE_LEARNING:resource:" + offeringId + ":" + resourceId;
                    default -> throw new IllegalArgumentException("Unknown course scope");
                };
                case ASSIGNMENT_REVIEW -> "ASSIGNMENT_REVIEW:" + feedbackId;
                case LEARNING_ANALYTICS -> "LEARNING_ANALYTICS:" + (offeringId == null ? "summary" : offeringId);
                case TEACHER_ANALYTICS -> "TEACHER_ANALYTICS:" + offeringId;
                case ASSIGNMENT_TUTORING -> throw new IllegalArgumentException("Legacy assignment is the sole writer");
            };
        }
        AiScopeRef ref() {
            return switch (type) {
                case "courseOffering", "studentRecords", "teacherOfferingAnalytics" -> new AiScopeRef(type,offeringId,null);
                case "courseChapter" -> new AiScopeRef(type,chapterId,offeringId);
                case "courseResource" -> new AiScopeRef(type,resourceId,offeringId);
                case "publishedReview" -> new AiScopeRef(type,feedbackId,null);
                default -> new AiScopeRef(type,null,null);
            };
        }
        static Scope from(Map<String,Object> row) {
            return new Scope(AiScenario.valueOf((String)row.get("scene")),(String)row.get("scope_type"),
                    (String)row.get("offering_id"),(String)row.get("chapter_id"),
                    (String)row.get("resource_id"),(String)row.get("feedback_id"));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String create(String owner, Scope scope) {
        // Object linkage is checked separately from scene authorization, even though C1 has no public caller.
        if (scope.resourceId()!=null && jdbc.queryForObject(
                "SELECT COUNT(*) FROM resources WHERE id=? AND offering_id=? AND chapter_id=?",
                Integer.class,scope.resourceId(),scope.offeringId(),scope.chapterId())!=1)
            throw CourseAccess.notFound();
        if (scope.feedbackId()!=null && jdbc.queryForObject(
                "SELECT COUNT(*) FROM feedback WHERE id=? AND offering_id=? AND student_id=? AND status='published'",
                Integer.class,scope.feedbackId(),scope.offeringId(),owner)!=1)
            throw CourseAccess.notFound();
        String id = id();
        var now = ts(clock.instant());
        jdbc.update("""
                INSERT INTO ai_conversations(id,owner_user_id,scene,scope_type,scope_key,
                offering_id,chapter_id,resource_id,feedback_id,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """,id,owner,scope.scene().name(),scope.type(),scope.key(),scope.offeringId(),
                scope.chapterId(),scope.resourceId(),scope.feedbackId(),now,now);
        return id;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public String enqueue(String owner,String conversation,String action,String message) {
        admission.lockUser(owner);
        var c = owned(owner,conversation);
        if (!"active".equals(c.get("status")))
            throw new BusinessException(HttpStatus.CONFLICT,"SESSION_CLOSED","会话已关闭。");
        String scope = (String)c.get("scope_key");
        var pending = jdbc.queryForList("SELECT id FROM ai_requests WHERE owner_user_id=? AND scope_key=? AND status IN ('queued','running')",
                String.class,owner,scope);
        if (!pending.isEmpty())
            throw new BusinessException(HttpStatus.CONFLICT,"AI_REQUEST_IN_PROGRESS","已有辅导请求正在处理。",
                    Map.of("pendingRequestRef","general:"+pending.getFirst()));
        var now = clock.instant();
        if ("COURSE_LEARNING".equals(c.get("scene")))
            admission.checkGeneralCourse(owner,(String)c.get("offering_id"),now);
        else admission.checkGeneral(owner,scope,now);
        String request = id();
        jdbc.update("""
                INSERT INTO ai_requests(id,conversation_id,owner_user_id,scope_key,action,content_expires_at,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,request,conversation,owner,scope,action,ts(now.plus(90,ChronoUnit.DAYS)),ts(now),ts(now));
        message(conversation,request,"user",message,null,now);
        return request;
    }

    public List<Map<String,Object>> messages(String owner,String conversation) {
        return messages(owner,conversation,0,Integer.MAX_VALUE);
    }

    public List<Map<String,Object>> messages(String owner,String conversation,long offset,int size) {
        owned(owner,conversation);
        var now = ts(clock.instant());
        return jdbc.queryForList("""
                SELECT m.id,m.sequence,m.role,m.created_at,m.request_id,r.review_policy_version,
                CASE WHEN r.content_purged_at IS NOT NULL OR m.content_purged_at IS NOT NULL OR r.content_expires_at<=? THEN NULL ELSE m.content END content,
                CASE WHEN r.content_purged_at IS NOT NULL OR m.content_purged_at IS NOT NULL OR r.content_expires_at<=? THEN NULL ELSE m.citations END citations,
                CASE WHEN r.content_purged_at IS NOT NULL OR m.content_purged_at IS NOT NULL OR r.content_expires_at<=? THEN 'retention_expired' ELSE NULL END content_unavailable_reason
                FROM ai_messages m JOIN ai_requests r ON r.id=m.request_id AND r.conversation_id=m.conversation_id
                WHERE m.conversation_id=? ORDER BY m.sequence LIMIT ? OFFSET ?
                """,now,now,now,conversation,size,offset);
    }

    public long countMessages(String conversation) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE conversation_id=?",Long.class,conversation);
    }

    /** Only retained, previously delivered replies need source reauthorization. */
    public List<String> reviewedVersions(String owner,String conversation){
        return jdbc.queryForList("""
                SELECT DISTINCT review_policy_version FROM ai_requests
                WHERE owner_user_id=? AND conversation_id=? AND status IN ('completed','fallback')
                  AND content_expires_at>? AND content_purged_at IS NULL
                """,String.class,owner,conversation,ts(clock.instant()));
    }

    public List<Map<String,Object>> conversations(String owner,Scope scope,long offset,int size) {
        return jdbc.queryForList("""
                SELECT c.*,
                (SELECT r.id FROM ai_requests r WHERE r.conversation_id=c.id AND r.status IN ('queued','running') LIMIT 1) pending_request_id,
                (SELECT MAX(m.created_at) FROM ai_messages m WHERE m.conversation_id=c.id) last_message_at
                FROM ai_conversations c WHERE c.owner_user_id=? AND c.scope_key=?
                ORDER BY c.updated_at DESC,c.id DESC LIMIT ? OFFSET ?
                """,owner,scope.key(),size,offset);
    }

    public long countConversations(String owner,Scope scope) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ai_conversations WHERE owner_user_id=? AND scope_key=?",
                Long.class,owner,scope.key());
    }

    public Map<String,Object> conversation(String owner,String id) { return owned(owner,id); }

    public Map<String,Object> request(String owner,String id) {
        var row = execution(id,owner);
        if (row==null) throw CourseAccess.notFound();
        return row;
    }

    public Map<String,Object> execution(String id) {
        return execution(id,null);
    }
    private Map<String,Object> execution(String id,String owner) {
        String sql="""
                SELECT r.*,c.scene,c.scope_type,c.offering_id,c.chapter_id,c.resource_id,c.feedback_id,
                       u.content question,a.content answer,a.citations answer_citations,a.content_purged_at answer_purged_at
                FROM ai_requests r JOIN ai_conversations c ON c.id=r.conversation_id
                LEFT JOIN ai_messages u ON u.request_id=r.id AND u.role='user'
                LEFT JOIN ai_messages a ON a.request_id=r.id AND a.role='assistant'
                WHERE r.id=?
                """;
        var rows=owner==null?jdbc.queryForList(sql,id):jdbc.queryForList(sql+" AND r.owner_user_id=?",id,owner);
        return rows.isEmpty()?null:rows.getFirst();
    }

    public List<Map<String,Object>> recentHistory(String conversation,String currentRequest) {
        return jdbc.queryForList("""
                SELECT m.role,m.content,m.citations
                FROM ai_messages m JOIN ai_requests r ON r.id=m.request_id
                WHERE m.conversation_id=? AND r.id<>? AND r.status IN ('completed','fallback')
                  AND r.content_expires_at>? AND r.content_purged_at IS NULL AND m.content_purged_at IS NULL
                  AND m.content IS NOT NULL
                ORDER BY m.sequence DESC LIMIT 6
                """,conversation,currentRequest,ts(clock.instant())).reversed();
    }

    public List<String> queued() {
        return jdbc.queryForList("SELECT id FROM ai_requests WHERE status='queued' AND content_expires_at>? ORDER BY created_at,id LIMIT 16",
                String.class,ts(clock.instant()));
    }

    public boolean expired(Map<String,Object> row) {
        return row.get("content_purged_at")!=null || !instant(row.get("content_expires_at")).isAfter(clock.instant());
    }

    static Instant instant(Object value) {
        if (value==null) return null;
        if (value instanceof Timestamp t) return t.toInstant();
        if (value instanceof Instant i) return i;
        if (value instanceof java.time.LocalDateTime t) return t.toInstant(java.time.ZoneOffset.UTC);
        throw new IllegalArgumentException("Unexpected database timestamp");
    }

    @Transactional
    public boolean claim(String request) {
        var now = ts(clock.instant());
        return jdbc.update("""
                UPDATE ai_requests SET status='running',started_at=?,updated_at=?
                WHERE id=? AND status='queued' AND content_expires_at>?
                """,now,now,request,now)==1;
    }

    /** Called only after scene authorization and context preparation, before each actual Provider call. */
    @Transactional
    public boolean reserveProviderCall(String request,String generationPolicyVersion) {
        if (generationPolicyVersion==null || generationPolicyVersion.isBlank())
            throw new IllegalArgumentException("Missing generation policy");
        var now=ts(clock.instant());
        return jdbc.update("""
                UPDATE ai_requests SET provider_call_count=provider_call_count+1,generation_policy_version=?,updated_at=?
                WHERE id=? AND status='running' AND provider_call_count<2 AND content_expires_at>?
                """,generationPolicyVersion,now,request,now)==1;
    }

    /** Usage values remain unknown if any reserved invocation lacks authoritative counts. */
    @Transactional
    public void recordUsage(String request,Integer inputTokens,Integer outputTokens) {
        if ((inputTokens!=null && inputTokens<0) || (outputTokens!=null && outputTokens<0))
            throw new IllegalArgumentException("Negative token count");
        jdbc.update("""
                UPDATE ai_requests SET
                input_tokens=CASE WHEN provider_call_count=1 THEN ? WHEN input_tokens IS NULL OR ? IS NULL THEN NULL ELSE input_tokens+? END,
                output_tokens=CASE WHEN provider_call_count=1 THEN ? WHEN output_tokens IS NULL OR ? IS NULL THEN NULL ELSE output_tokens+? END
                WHERE id=? AND status='running' AND provider_call_count>0
                """,inputTokens,inputTokens,inputTokens,outputTokens,outputTokens,outputTokens,request);
    }

    /** Internal persistence of an already reviewed output, after adapter revalidation. */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public boolean deliverReviewed(String request,String policyVersion,String content,String citationsJson) {
        if (policyVersion==null || policyVersion.isBlank() || content==null || content.isBlank())
            throw new IllegalArgumentException("Missing reviewed result");
        var now = clock.instant();
        int updated = jdbc.update("""
                UPDATE ai_requests SET status='completed',review_policy_version=?,completed_at=?,updated_at=?
                WHERE id=? AND status='running' AND provider_call_count>0 AND content_expires_at>?
                """,policyVersion,ts(now),ts(now),request,ts(now));
        if (updated==0) return false;
        String conversation = jdbc.queryForObject("SELECT conversation_id FROM ai_requests WHERE id=?",String.class,request);
        message(conversation,request,"assistant",content,citationsJson,now);
        return true;
    }

    @Transactional
    public boolean fail(String request,String error) {
        var now = ts(clock.instant());
        return jdbc.update("""
                UPDATE ai_requests SET status='failed',error_code=?,completed_at=?,updated_at=?
                WHERE id=? AND status='running'
                """,error,now,now,request)==1;
    }

    /** Single-consumer startup recovery; never apply indiscriminately in a multi-instance deployment. */
    @Transactional
    public int recoverRunning() {
        var now = ts(clock.instant());
        return jdbc.update("""
                UPDATE ai_requests SET status='failed',error_code='PROVIDER_RESULT_UNKNOWN',completed_at=?,updated_at=?
                WHERE status='running'
                """,now,now);
    }

    @Transactional
    public int purgeExpired() {
        var now = ts(clock.instant());
        expirePending();
        jdbc.update("""
                UPDATE ai_messages m JOIN ai_requests r ON r.id=m.request_id
                SET m.content=NULL,m.citations=NULL,m.content_purged_at=?
                WHERE r.content_expires_at<=? AND r.status IN ('completed','fallback','failed') AND m.content_purged_at IS NULL
                """,now,now);
        return jdbc.update("""
                UPDATE ai_requests SET content_purged_at=?
                WHERE content_expires_at<=? AND status IN ('completed','fallback','failed') AND content_purged_at IS NULL
                """,now,now);
    }

    @Transactional
    public int expirePending() {
        var now=ts(clock.instant());
        return jdbc.update("""
                UPDATE ai_requests SET status='failed',error_code='HISTORY_EXPIRED',completed_at=?,updated_at=?
                WHERE content_expires_at<=? AND status IN ('queued','running')
                """,now,now,now);
    }

    private Map<String,Object> owned(String owner,String conversation) {
        var rows=jdbc.queryForList("SELECT * FROM ai_conversations WHERE id=? AND owner_user_id=?",conversation,owner);
        if(rows.isEmpty()) throw CourseAccess.notFound();
        return rows.getFirst();
    }
    private void message(String conversation,String request,String role,String content,String citations,Instant now) {
        var sequence=jdbc.queryForObject("SELECT next_message_sequence FROM ai_conversations WHERE id=? FOR UPDATE",Integer.class,conversation);
        jdbc.update("UPDATE ai_conversations SET next_message_sequence=next_message_sequence+1,updated_at=? WHERE id=?",ts(now),conversation);
        jdbc.update("""
                INSERT INTO ai_messages(id,conversation_id,request_id,sequence,role,content,citations,created_at)
                VALUES(?,?,?,?,?,?,?,?)
                """,id(),conversation,request,sequence,role,content,citations,ts(now));
    }
    private static Timestamp ts(Instant value) { return Timestamp.from(value); }
    private static String id() { return UUID.randomUUID().toString(); }
}
