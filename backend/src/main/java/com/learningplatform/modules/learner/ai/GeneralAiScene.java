package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import java.util.List;
import java.util.Map;

/** The shared general adapter owns lifecycle; each scene supplies authorization and a bounded context. */
interface GeneralAiScene {
    /** A changed candidate set cannot safely produce a stable execution snapshot. */
    final class ContextChanged extends RuntimeException {}
    record Resolved(AiGeneralStore.Scope scope, boolean active) {}
    record Prepared(String policyVersion, TutoringProvider.Context context, List<Map<String,Object>> citations,
                    List<String> localMaterials) {
        public Prepared { citations=List.copyOf(citations); localMaterials=List.copyOf(localMaterials); }
        public Prepared(String policyVersion,TutoringProvider.Context context,List<Map<String,Object>> citations){
            this(policyVersion,context,citations,List.of());
        }
    }
    AiScenario scenario();
    boolean opened();
    boolean dataApproved();
    List<String> actions();
    String boundary();
    Resolved resolve(UserDTO user,AiScopeRef ref,boolean lock);
    /** The owner is the authenticated/persisted request owner, never a client-supplied field. */
    Prepared prepare(String owner,Resolved resolved,String action,String question,List<String> history,boolean lock);
    /** Some data scopes must use the current snapshot only, not historical assistant text. */
    default boolean outboundHistory(){return true;}
    /** Aggregate scenes may require a second source-authorization check for a stored reply. */
    default boolean historySourceCheck(Resolved resolved){return false;}
    default boolean historyReadable(String owner,Resolved resolved,List<String> reviewedVersions){return true;}
    boolean accepts(Prepared prepared,TutoringProvider.Output output);
    /** A scene may render trusted deterministic data separately from an approved model suggestion. */
    default String deliveryContent(Prepared prepared,TutoringProvider.Output output){return output.content();}
    boolean citationVisible(Resolved resolved,String resourceId,boolean lock);
}
