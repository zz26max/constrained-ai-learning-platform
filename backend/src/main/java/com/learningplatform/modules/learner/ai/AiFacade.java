package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;
import java.util.HashMap;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.learningplatform.modules.tutoring.service.TutoringJson.map;

/** Shared public boundary; each registered adapter owns its business authorization and scene gate. */
@Service
public class AiFacade {
    private final Map<AiScenario,AiSceneAdapter> byScene;
    private final Map<String,AiSceneAdapter> byNamespace;
    public AiFacade(List<AiSceneAdapter> adapters) {
        var scenes = new EnumMap<AiScenario,AiSceneAdapter>(AiScenario.class);
        var namespaces = new HashMap<String,AiSceneAdapter>();
        for (var adapter : adapters) {
            for (var scene : adapter.scenes())
                if (scenes.putIfAbsent(scene,adapter)!=null) throw new IllegalStateException("Duplicate AI scene");
            if (namespaces.putIfAbsent(adapter.refNamespace(),adapter)!=null)
                throw new IllegalStateException("Duplicate AI reference namespace");
        }
        byScene=Map.copyOf(scenes); byNamespace=Map.copyOf(namespaces);
    }

    public Map<String,Object> capabilities(UserDTO user, AiScopeRef scope) {
        var adapter = byScene.get(scope.candidate(user));
        var data = adapter != null
                ? adapter.capabilities(user, scope)
                : map("enabled",false,"historyAvailable",false,"allowedActions",List.of(),
                      "maxHintLevel",null,"boundaryText","该场景尚未开放。",
                      "highestDeliveredHintLevel",null,"requireAttemptFromLevel",null,"hintQuotaExhausted",null);
        var result = new java.util.LinkedHashMap<>(data);
        result.put("scopeRef",scope);
        return result;
    }
    public Map<String,Object> list(UserDTO user, AiScopeRef scope, int page, int size) {
        AssignmentInput.page(page,size);
        return requireAdapter(user, scope).list(user,scope,page,size);
    }
    public Map<String,Object> create(UserDTO user, Map<String,Object> body) {
        if (!body.keySet().equals(java.util.Set.of("scopeRef")) || !(body.get("scopeRef") instanceof Map<?,?> raw))
            throw AssignmentInput.invalidRequest();
        var scope = AiScopeRef.from(raw);
        return requireAdapter(user,scope).create(user,scope);
    }
    public Map<String,Object> messages(UserDTO user,String ref,int page,int size) {
        return adapterForRef(ref).messages(user,ref,page,size);
    }
    public Map<String,Object> send(UserDTO user,String ref,Map<String,Object> body) {
        return adapterForRef(ref).send(user,ref,body);
    }
    public Map<String,Object> request(UserDTO user,String ref) {
        return adapterForRef(ref).request(user,ref);
    }
    private AiSceneAdapter requireAdapter(UserDTO user,AiScopeRef scope) {
        var adapter=byScene.get(scope.candidate(user));
        if (adapter==null)
            throw new BusinessException(HttpStatus.CONFLICT,"AI_DISABLED","该场景尚未开放。");
        return adapter;
    }
    private AiSceneAdapter adapterForRef(String ref) {
        int separator=ref==null ? -1 : ref.indexOf(':');
        if (separator<1) throw CourseAccess.notFound();
        var adapter=byNamespace.get(ref.substring(0,separator));
        if(adapter==null) throw CourseAccess.notFound();
        return adapter;
    }
}
