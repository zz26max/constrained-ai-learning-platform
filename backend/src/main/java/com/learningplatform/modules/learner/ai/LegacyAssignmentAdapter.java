package com.learningplatform.modules.learner.ai;

import static com.learningplatform.modules.tutoring.service.TutoringJson.map;
import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.tutoring.service.TutoringService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/** No shadow write or policy bypass: the original service remains the source of truth. */
@Component
public class LegacyAssignmentAdapter implements AiSceneAdapter {
    private final TutoringService tutoring;
    public LegacyAssignmentAdapter(TutoringService tutoring) { this.tutoring = tutoring; }

    public Set<AiScenario> scenes() { return Set.of(AiScenario.ASSIGNMENT_TUTORING); }
    public String refNamespace() { return "legacy"; }

    public Map<String,Object> capabilities(UserDTO user, AiScopeRef scope) {
        return tutoring.capabilities(user, scope.objectId());
    }
    public Map<String,Object> list(UserDTO user, AiScopeRef scope, int page, int size) {
        return page(tutoring.sessions(user, scope.objectId(), page, size), r ->
                map("conversationRef", AiReference.legacy(r.get("id")), "scopeRef", scope,
                    "createdAt", r.get("createdAt"), "status", r.get("status"),
                    "pendingRequestRef", AiReference.legacy(r.get("pendingRequestId")),
                    "lastMessageAt", r.get("lastMessageAt")));
    }
    public Map<String,Object> create(UserDTO user, AiScopeRef scope) {
        var created = tutoring.create(user, Map.of("assignmentId", scope.objectId()));
        return map("conversationRef", AiReference.legacy(created.get("id")), "scopeRef", scope,
                "createdAt", created.get("createdAt"), "status", "active",
                "pendingRequestRef", null, "lastMessageAt", null);
    }
    public Map<String,Object> messages(UserDTO user, String ref, int page, int size) {
        return page(tutoring.messages(user, AiReference.requireLegacy(ref), page, size), r ->
                map("id",r.get("id"),"sequence",r.get("sequence"),
                    "role","student".equals(r.get("role")) ? "user" : r.get("role"),
                    "content",r.get("content"),"createdAt",r.get("createdAt"),
                    "requestRef",AiReference.legacy(r.get("tutoringRequestId")),
                    "mode",r.get("mode"),"hintLevel",r.get("hintLevel"),"policyVersion",r.get("policyVersion"),
                    "contentUnavailableReason",r.get("contentUnavailableReason"),"citations",r.get("citations")));
    }
    public Map<String,Object> send(UserDTO user, String ref, Map<String,Object> body) {
        if (!Set.of("action","message","studentAttempt","workspaceRevision").containsAll(body.keySet()))
            throw AssignmentInput.invalidRequest();
        var legacy = map("action",body.get("action"),"content",body.get("message"),
                        "studentAttempt",body.get("studentAttempt"),"workspaceRevision",body.get("workspaceRevision"));
        try {
            var sent = tutoring.send(user, AiReference.requireLegacy(ref), legacy);
            return map("requestRef",AiReference.legacy(sent.get("tutoringRequestId")),"status",sent.get("status"));
        } catch (BusinessException e) {
            if (!"AI_REQUEST_IN_PROGRESS".equals(e.getCode())) throw e;
            // Preserve the old endpoint's raw ID contract; normalize only this new boundary.
            throw new BusinessException(e.getStatus(),e.getCode(),e.getMessage(),
                    Map.of("pendingRequestRef",AiReference.legacy(e.getDetails().get("pendingRequestId"))));
        }
    }
    public Map<String,Object> request(UserDTO user, String ref) {
        var r = tutoring.request(user, AiReference.requireLegacy(ref));
        return map("requestRef",AiReference.legacy(r.get("id")),"conversationRef",AiReference.legacy(r.get("sessionId")),
                "status",r.get("status"),"result",r.get("result"),"error",r.get("error"),
                "createdAt",r.get("createdAt"),"completedAt",r.get("completedAt"));
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> page(Map<String,Object> raw, Function<Map<String,Object>,Map<String,Object>> mapper) {
        var items = ((List<Map<String,Object>>)raw.get("items")).stream().map(mapper).toList();
        return map("items",items,"page",raw.get("page"),"pageSize",raw.get("pageSize"),"total",raw.get("total"));
    }
}
