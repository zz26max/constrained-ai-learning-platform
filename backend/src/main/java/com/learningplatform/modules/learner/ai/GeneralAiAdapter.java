package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import static com.learningplatform.modules.tutoring.service.TutoringJson.map;

/** Public adapter for all registered general scenes; legacy assignment remains independent. */
@Component
public class GeneralAiAdapter implements AiSceneAdapter {
    private final Map<AiScenario,GeneralAiScene> scenes;
    private final AiGeneralStore store;
    private final AiAdmission admission;
    private final UserMapper users;
    private final JdbcTemplate jdbc;
    private final TutoringProvider provider;
    private final ObjectMapper json;

    GeneralAiAdapter(List<GeneralAiScene> registered,AiGeneralStore store,AiAdmission admission,
                     UserMapper users,JdbcTemplate jdbc,TutoringProvider provider,ObjectMapper json) {
        var map=new EnumMap<AiScenario,GeneralAiScene>(AiScenario.class);
        for(var scene:registered)if(map.putIfAbsent(scene.scenario(),scene)!=null)
            throw new IllegalStateException("Duplicate general AI scene");
        this.scenes=Map.copyOf(map);this.store=store;this.admission=admission;
        this.users=users;this.jdbc=jdbc;this.provider=provider;this.json=json;
    }
    public Set<AiScenario> scenes(){return scenes.keySet();}
    public String refNamespace(){return "general";}
    boolean anyOpened(){return scenes.values().stream().anyMatch(GeneralAiScene::opened);}

    public Map<String,Object> capabilities(UserDTO user,AiScopeRef ref){
        var scene=scenes.get(ref.candidate(user));
        if(scene==null||!scene.opened())return map("enabled",false,"historyAvailable",false,
                "allowedActions",List.of(),"maxHintLevel",null,"boundaryText","该场景尚未开放。",
                "highestDeliveredHintLevel",null,"requireAttemptFromLevel",null,"hintQuotaExhausted",null);
        var resolved=scene.resolve(user,ref,false);
        boolean enabled=available(scene,resolved);
        return map("enabled",enabled,"historyAvailable",true,"allowedActions",enabled?scene.actions():List.of(),
                "maxHintLevel",null,"boundaryText",scene.boundary(),
                "highestDeliveredHintLevel",null,"requireAttemptFromLevel",null,"hintQuotaExhausted",null);
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> list(UserDTO user,AiScopeRef ref,int page,int size){
        AssignmentInput.page(page,size);
        var scene=openScene(ref.candidate(user));
        var resolved=scene.resolve(user,ref,true);
        lockReader(user.id(),scene,resolved);
        var items=store.conversations(user.id(),resolved.scope(),offset(page,size),size).stream()
                .map(this::conversationView).toList();
        return page(items,page,size,store.countConversations(user.id(),resolved.scope()));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> create(UserDTO user,AiScopeRef ref){
        var scene=openScene(ref.candidate(user));
        var resolved=scene.resolve(user,ref,true);
        requireWrite(scene,resolved);
        admission.lockUser(user.id());
        verifyCurrentRole(user.id(),scene,resolved);
        return conversationView(store.conversation(user.id(),store.create(user.id(),resolved.scope())));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> messages(UserDTO user,String ref,int page,int size){
        if(!anyOpened())throw CourseAccess.notFound();
        AssignmentInput.page(page,size);
        var id=AiReference.requireGeneral(ref);
        var authorized=owned(user,store.conversation(user.id(),id),true);
        var rows=store.messages(user.id(),id,offset(page,size),size);
        if(authorized.scene().historySourceCheck(authorized.resolved())){
            var versions=new ArrayList<>(store.reviewedVersions(user.id(),id));
            // Check the exact retained assistant rows returned, even if expiry/purge races with the query.
            rows.stream().filter(r->"assistant".equals(r.get("role"))&&r.get("content")!=null)
                    .map(r->Objects.toString(r.get("review_policy_version"),"")).forEach(versions::add);
            if(!authorized.scene().historyReadable(user.id(),authorized.resolved(),versions))throw CourseAccess.notFound();
        }
        lockReader(user.id(),authorized.scene(),authorized.resolved());
        var items=rows.stream().map(r->
                map("id",r.get("id"),"requestRef",AiReference.general(r.get("request_id")),
                    "sequence",r.get("sequence"),"role",r.get("role"),"content",r.get("content"),
                    "createdAt",AiGeneralStore.instant(r.get("created_at")),"mode",null,"hintLevel",null,
                    "policyVersion",null,"contentUnavailableReason",r.get("content_unavailable_reason"),
                    "citations",visibleCitations(authorized,r.get("citations")))).toList();
        return page(items,page,size,store.countMessages(id));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public Map<String,Object> send(UserDTO user,String ref,Map<String,Object> body){
        if(!anyOpened())throw CourseAccess.notFound();
        var id=AiReference.requireGeneral(ref);
        var a=owned(user,store.conversation(user.id(),id),true);
        requireWrite(a.scene(),a.resolved());
        verifyHistorySource(user.id(),a,id);
        if(!Set.of("action","message","studentAttempt","workspaceRevision").containsAll(body.keySet()))
            throw AssignmentInput.invalidRequest();
        if(!(body.get("action") instanceof String action)||!a.scene().actions().contains(action)
                ||!(body.get("message") instanceof String message)||message.codePointCount(0,message.length())>4000
                ||("ask".equals(action)&&message.isBlank())
                ||body.get("studentAttempt")!=null||body.get("workspaceRevision")!=null)throw AssignmentInput.invalid();
        admission.lockUser(user.id());
        verifyCurrentRole(user.id(),a.scene(),a.resolved());
        return map("requestRef",AiReference.general(store.enqueue(user.id(),id,action,message)),"status","queued");
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> request(UserDTO user,String ref){
        if(!anyOpened())throw CourseAccess.notFound();
        var r=store.request(user.id(),AiReference.requireGeneral(ref));
        var a=owned(user,r,true);
        String status=(String)r.get("status");
        boolean terminal="completed".equals(status)||"fallback".equals(status);
        boolean expired=store.expired(r)||r.get("answer_purged_at")!=null;
        if(terminal&&!expired&&a.scene().historySourceCheck(a.resolved())&&
                !a.scene().historyReadable(user.id(),a.resolved(),List.of(Objects.toString(r.get("review_policy_version"),""))))
            throw CourseAccess.notFound();
        lockReader(user.id(),a.scene(),a.resolved());
        var result=terminal?map("content",expired?null:r.get("answer"),
                "citations",expired?List.of():visibleCitations(a,r.get("answer_citations")),
                "contentUnavailableReason",expired?"retention_expired":null,
                "mode",null,"hintLevel",null,"policyVersion",null,"generationPolicyVersion",null,"nextAction",null):null;
        return map("requestRef",ref,"conversationRef",AiReference.general(r.get("conversation_id")),"status",status,
                "result",result,"error",r.get("error_code")==null?null:
                    map("code",r.get("error_code"),"message","本次学习辅助未生成可交付回复，请返回讲义或稍后重试。"),
                "createdAt",AiGeneralStore.instant(r.get("created_at")),
                "completedAt",AiGeneralStore.instant(r.get("completed_at")));
    }

    record Authorized(GeneralAiScene scene,GeneralAiScene.Resolved resolved){}
    record Execution(GeneralAiScene scene,GeneralAiScene.Prepared prepared){}
    record Preparation(Execution execution,String error){}

    /** Rebuild current data in a short transaction; no network calls while holding locks. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Preparation prepare(String id){return prepareCurrent(id);}

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public String reserve(String id,Execution previous){
        var current=prepareCurrent(id);
        if(current.execution()==null)return current.error();
        if(!current.execution().equals(previous))return "POLICY_REJECTED";
        return store.reserveProviderCall(id,previous.prepared().policyVersion())?null:"POLICY_REJECTED";
    }

    @Transactional(isolation=Isolation.READ_COMMITTED,rollbackFor=Exception.class)
    public void deliver(String id,Execution previous,TutoringProvider.Output output){
        var current=prepareCurrent(id);
        if(current.execution()==null){store.fail(id,current.error());return;}
        if(!current.execution().equals(previous)||!previous.scene().accepts(previous.prepared(),output)){
            store.fail(id,"POLICY_REJECTED");return;
        }
        if(!store.deliverReviewed(id,previous.prepared().policyVersion(),previous.scene().deliveryContent(previous.prepared(),output),
                json.writeValueAsString(previous.prepared().citations())))store.fail(id,"HISTORY_EXPIRED");
    }

    private void verifyHistorySource(String owner,Authorized a,String conversation){
        if(a.scene().historySourceCheck(a.resolved())&&
                !a.scene().historyReadable(owner,a.resolved(),store.reviewedVersions(owner,conversation)))
            throw CourseAccess.notFound();
    }

    private Preparation prepareCurrent(String id){
        var r=store.execution(id);
        if(r==null||!"running".equals(r.get("status")))return rejected("POLICY_REJECTED");
        if(store.expired(r))return rejected("HISTORY_EXPIRED");
        var owner=(String)r.get("owner_user_id");
        try{
            var user=users.findActiveIdentityById(owner).orElse(null);
            if(user==null)return rejected("MEMBERSHIP_REVOKED");
            var a=owned(user,r,true);
            if(!a.resolved().active())return rejected("OFFERING_ARCHIVED");
            if(!a.scene().dataApproved()||!a.scene().actions().contains(r.get("action")))return rejected("POLICY_REJECTED");
            if(!provider.available())return rejected("PROVIDER_UNAVAILABLE");
            if(!(r.get("question") instanceof String question))return rejected("HISTORY_EXPIRED");
            var history=new ArrayList<String>();
            if(a.scene().outboundHistory()){
                for(var row:store.recentHistory((String)r.get("conversation_id"),id)){
                    var citations=readCitations(row.get("citations"));
                    if(!citations.isEmpty()&&visibleCitations(a,row.get("citations")).size()!=citations.size())continue;
                    history.add(row.get("role")+": "+row.get("content"));
                }
            }
            var p=a.scene().prepare(owner,a.resolved(),(String)r.get("action"),question,history,true);
            verifyHistorySource(owner,a,(String)r.get("conversation_id"));
            // Keep domain snapshot locks before the account lock (admission uses the same order).
            // The account/role is revalidated before any context leaves this short transaction.
            if(jdbc.queryForList("SELECT id FROM users WHERE id=? AND status='active' FOR SHARE",String.class,owner).isEmpty())
                return rejected("MEMBERSHIP_REVOKED");
            verifyCurrentRole(owner,a.scene(),a.resolved());
            return new Preparation(new Execution(a.scene(),p),null);
        }catch(GeneralAiScene.ContextChanged changed){
            return rejected("POLICY_REJECTED");
        }catch(BusinessException e){
            return rejected("OFFERING_ARCHIVED".equals(e.getCode())?"OFFERING_ARCHIVED":"MEMBERSHIP_REVOKED");
        }
    }

    private Authorized owned(UserDTO user,Map<String,Object> row,boolean lock){
        if(!user.id().equals(row.get("owner_user_id")))throw CourseAccess.notFound();
        var scope=AiGeneralStore.Scope.from(row);
        var scene=scenes.get(scope.scene());
        if(scene==null||!scene.opened()||!scope.key().equals(row.get("scope_key")))throw CourseAccess.notFound();
        var resolved=scene.resolve(user,scope.ref(),lock);
        if(!scope.equals(resolved.scope()))throw CourseAccess.notFound();
        return new Authorized(scene,resolved);
    }

    private void verifyCurrentRole(String owner,GeneralAiScene scene,GeneralAiScene.Resolved resolved){
        var actual=users.findActiveIdentityById(owner).orElseThrow(CourseAccess::notFound);
        if(actual.roles()==null||resolved.scope().ref().candidate(actual)!=scene.scenario())throw CourseAccess.notFound();
    }
    private void lockReader(String owner,GeneralAiScene scene,GeneralAiScene.Resolved resolved){
        if(jdbc.queryForList("SELECT id FROM users WHERE id=? AND status='active' FOR SHARE",String.class,owner).isEmpty())
            throw CourseAccess.notFound();
        verifyCurrentRole(owner,scene,resolved);
    }
    private GeneralAiScene openScene(AiScenario scenario){
        var scene=scenes.get(scenario);
        if(scene==null||!scene.opened())throw disabled();
        return scene;
    }
    private boolean available(GeneralAiScene scene,GeneralAiScene.Resolved r){
        return scene.opened()&&scene.dataApproved()&&r.active()&&provider.available();
    }
    private void requireWrite(GeneralAiScene scene,GeneralAiScene.Resolved r){
        if(!r.active())throw new BusinessException(HttpStatus.CONFLICT,"OFFERING_ARCHIVED","教学班已归档。");
        if(!available(scene,r))throw disabled();
    }
    private static BusinessException disabled(){return new BusinessException(HttpStatus.CONFLICT,"AI_DISABLED","该场景尚未开放或暂时不可生成。");}
    private static Preparation rejected(String error){return new Preparation(null,error);}
    private static long offset(int page,int size){return (long)(page-1)*size;}
    private static Map<String,Object> page(List<?> items,int page,int size,long total){return map("items",items,"page",page,"pageSize",size,"total",total);}
    private Map<String,Object> conversationView(Map<String,Object> r){
        return map("conversationRef",AiReference.general(r.get("id")),"scopeRef",AiGeneralStore.Scope.from(r).ref(),
                "createdAt",AiGeneralStore.instant(r.get("created_at")),"status",r.get("status"),
                "pendingRequestRef",AiReference.general(r.get("pending_request_id")),
                "lastMessageAt",AiGeneralStore.instant(r.get("last_message_at")));
    }
    private List<Map<String,Object>> visibleCitations(Authorized a,Object value){
        return readCitations(value).stream().filter(c->c.get("resourceId") instanceof String id
                &&c.get("title") instanceof String&&a.scene().citationVisible(a.resolved(),id,true)).limit(3).toList();
    }
    @SuppressWarnings("unchecked")
    private List<Map<String,Object>> readCitations(Object value){
        if(value==null)return List.of();
        return json.readValue(value.toString(),new tools.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
    }
}
