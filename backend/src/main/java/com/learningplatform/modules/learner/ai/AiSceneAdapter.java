package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import java.util.Map;
import java.util.Set;

/**
 * Unified entry contract: registered adapters own their business authorization and actual request lifecycle.
 * An absent adapter is disabled; general scenes remain behind their own opening and data approval gates.
 */
interface AiSceneAdapter {
    Set<AiScenario> scenes();
    String refNamespace();
    Map<String,Object> capabilities(UserDTO user,AiScopeRef scope);
    Map<String,Object> list(UserDTO user,AiScopeRef scope,int page,int size);
    Map<String,Object> create(UserDTO user,AiScopeRef scope);
    Map<String,Object> messages(UserDTO user,String ref,int page,int size);
    Map<String,Object> send(UserDTO user,String ref,Map<String,Object> body);
    Map<String,Object> request(UserDTO user,String ref);
}
