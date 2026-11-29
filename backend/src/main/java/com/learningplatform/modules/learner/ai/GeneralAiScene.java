package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import java.util.List;
import java.util.Map;

/** The shared general adapter owns lifecycle; each scene supplies authorization and a bounded context. */
interface GeneralAiScene {
    record Resolved(AiGeneralStore.Scope scope, boolean active) {}
    record Prepared(String policyVersion, TutoringProvider.Context context, List<Map<String,Object>> citations) {
        public Prepared { citations=List.copyOf(citations); }
    }
    AiScenario scenario();
    boolean opened();
    boolean dataApproved();
    List<String> actions();
    String boundary();
    Resolved resolve(UserDTO user,AiScopeRef ref,boolean lock);
    Prepared prepare(Resolved resolved,String action,String question,List<String> history,boolean lock);
    boolean accepts(Prepared prepared,TutoringProvider.Output output);
    boolean citationVisible(Resolved resolved,String resourceId,boolean lock);
}
