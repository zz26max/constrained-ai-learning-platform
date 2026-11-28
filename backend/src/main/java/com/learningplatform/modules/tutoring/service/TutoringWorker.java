package com.learningplatform.modules.tutoring.service;
import static com.learningplatform.modules.tutoring.mapper.TutoringSql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.annotation.PreDestroy;
import com.learningplatform.modules.tutoring.mapper.TutoringMapper;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
import com.learningplatform.modules.learner.ai.AiProviderExecution;
import static com.learningplatform.modules.tutoring.service.TutoringJson.map;
/** Bounded in-process dispatcher. Every database transaction ends before network calls. */
@Component
@EnableScheduling
public class TutoringWorker {
 private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(TutoringWorker.class);
 private final com.learningplatform.modules.courses.mapper.AssignmentMapper assignments;private final TutoringService service;private final TutoringMapper db;private final TutoringJson json;private final Clock clock;private final TutoringProvider provider;private final TransactionTemplate tx;private final com.learningplatform.modules.learner.ai.AiScenarioResolver scenarioResolver;private final com.learningplatform.modules.learner.ai.TutorPolicyResolver tutorPolicyResolver;private final TutoringContextService contextService;private final boolean cleanup;
 private final ThreadPoolExecutor pool=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16),r->{Thread t=new Thread(r,"tutoring-worker");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
 private volatile boolean ready;
 @Value("${AI_WORKER_ENABLED:true}") private boolean enabled=true;
 /** 消融开关：AI_ABLATION_DISABLE=static,intercept_input,... 只用于实验，默认空。 */
 @Value("${AI_ABLATION_DISABLE:}") private String ablation="";
 private volatile Set<String> ablationLayers;
 static final Set<String> ABLATION_LAYERS=Set.of("rag","static","intercept_input","intercept_output","graded_hints");
 private final com.learningplatform.modules.analytics.service.LearningEventService events;
 public TutoringWorker(TutoringService service,TutoringMapper db,TutoringJson json,Clock clock,com.learningplatform.modules.courses.mapper.AssignmentMapper assignments,TutoringProvider provider,PlatformTransactionManager manager,com.learningplatform.modules.analytics.service.LearningEventService events,com.learningplatform.modules.learner.ai.AiScenarioResolver scenarioResolver,com.learningplatform.modules.learner.ai.TutorPolicyResolver tutorPolicyResolver,TutoringContextService contextService,@Value("${AI_RETENTION_CLEANUP_ENABLED:false}") boolean cleanup){this.scenarioResolver=scenarioResolver;this.tutorPolicyResolver=tutorPolicyResolver;this.contextService=contextService;this.assignments=assignments;this.events=events;this.service=service;this.db=db;this.json=json;this.clock=clock;this.provider=provider;this.cleanup=cleanup;tx=new TransactionTemplate(manager);tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);}
 @EventListener(ApplicationReadyEvent.class) public synchronized void recover(){if(!enabled||ready)return;try{recoverRunning();ready=true;}catch(RuntimeException unavailable){ready=false;logFailure(null,"startup_recovery","INTERNAL_ERROR",unavailable);}}
 public int recoverRunning(){return db.update(RECOVER_RUNNING,clock.instant(),clock.instant());}
 @Scheduled(fixedDelayString="${AI_QUEUE_SCAN_MS:1000}") public void scan(){if(!enabled)return;if(!ready){recover();if(!ready)return;}for(var r:db.list(LIST_QUEUED)){try{pool.execute(()->execute((String)r.get("id")));}catch(RejectedExecutionException full){break;}}}
 @PreDestroy public void close(){ready=false;pool.shutdownNow();}
 @Scheduled(fixedDelayString="${AI_RETENTION_SCAN_MS:3600000}") public void retention(){if(cleanup)purgeExpired();}
 public void purgeExpired(){tx.executeWithoutResult(status->{Instant now=clock.instant();db.update(PURGE_MESSAGES,now,now);db.update(PURGE_DISCLOSURE,now,now);db.update(PURGE_REQUESTS,now,now);});}
 @SuppressWarnings("unchecked") public void execute(String id){
  if(db.update(CLAIM_REQUEST,clock.instant(),clock.instant(),id)!=1)return;
  try{
   var request=db.one(FIND_REQUEST,id);var a=service.assignment((String)request.get("assignment_id"));var policy=service.currentPolicy(a);String pid=a.currentAiPolicyId();
   if(service.expired(request)){fail(id,"HISTORY_EXPIRED");return;}
   String blocked=deliveryBlocked(request,a);if(blocked!=null){fail(id,blocked);return;}
   var scenario=scenarioResolver.resolveForStudentRequest(a,true);
   var decision=tutorPolicyResolver.resolve(scenario,policy);
   if(pid==null||!decision.supportsAssignmentTutoring()){fail(id,"POLICY_REJECTED");return;}
   int requestedLevel=((Number)request.get("hint_level")).intValue();if(disabled("graded_hints"))requestedLevel=1;String savedAttempt=(String)request.get("student_attempt");
   if(!((List<?>)policy.get("allowedActions")).contains(request.get("action"))||!decision.allowsHintLevel(requestedLevel)||(requestedLevel>=((Number)policy.get("requireAttemptFromLevel")).intValue()&&(savedAttempt==null||savedAttempt.isBlank()))){deliver(id,pid,policy,null,"POLICY_REJECTED");return;}
   var historyRows=db.list(LIST_REVIEWED_HISTORY,request.get("student_id"),request.get("assignment_id"));
   boolean expired=db.count(COUNT_EXPIRED_HISTORY,request.get("student_id"),request.get("assignment_id"),clock.instant())>0;
   var history=new ArrayList<String>();for(var row:historyRows)if(!service.expired(row)){var value=json.read(row.get("result"));if(value!=null&&value.get("content") instanceof String text)history.add(Objects.toString(row.get("content"),"")+"\n"+Objects.toString(row.get("student_attempt"),"")+"\n"+text);}
   String question=(String)request.get("content"),attempt=(String)request.get("student_attempt"),workspace=(String)request.get("workspace_snapshot");
   var materials=new ArrayList<String>();materials.add(a.description());for(var requirement:assignments.getRequirements(a.id()))materials.add(requirement.requirementText());
   var selection=disabled("rag")?TutoringRetrieval.EMPTY:retrieve(a,Objects.toString(question,""),Objects.toString(attempt,""));
   materials.addAll(selection.materials());
   if(db.count(COUNT_DISCLOSED_CHARACTERS,request.get("student_id"),request.get("assignment_id"))>=12000){deliver(id,pid,policy,null,"OUTPUT_REJECTED");return;}
   if(expired){deliver(id,pid,policy,null,"HISTORY_EXPIRED");return;}
   int level=requestedLevel;var modes=decision.allowedModes();
    // v2 软限制：外发文本命中敏感模式的片段（关键词连同其值）先摘除；越界意图不再预拒，交由输出闸门与生成式兜底收口。
    boolean strip=!disabled("intercept_input");
    var findings="concept".equals(request.get("action"))?StaticCheck.EMPTY:staticContext(a.id(),Objects.toString(request.get("student_id"),null),request.get("workspace_revision") instanceof Number revision?revision.intValue():null);
   var outcome=AiProviderExecution.run(provider::available,()->{
    var aiContext=contextService.assemble((String)request.get("student_id"),a,scenario,selection.citations());
    if(!aiContext.accessible())return null;
    // 内部 AiContext 不作为供应商输入；只投影有限的教学方式建议。
    return new TutoringProvider.Context((String)request.get("action"),level,((Number)policy.get("maxOutputTokens")).intValue(),modes,TutoringService.boundary(),
      TutoringSafety.redact(question,strip),TutoringSafety.redact(attempt,strip),TutoringSafety.redact(workspace,strip),
      strip?redactEach(materials):materials,strip?redactEach(history):history,
      strip?redactEach(findings.findings()):findings.findings(),strip?redactEach(findings.directives()):findings.directives(),LearnerGuidance.from(aiContext));
   },()->db.update(RESERVE_PROVIDER_CALL,pid,clock.instant(),id)==1,provider::generate,
    output->db.update(ACCUMULATE_USAGE,output.inputTokens(),output.inputTokens(),output.inputTokens(),output.outputTokens(),output.outputTokens(),output.outputTokens(),id),
    (context,output)->disabled("intercept_output")||(TutoringSafety.acceptable(output,level,decision,context.maxOutputTokens(),history)&&TutoringFeedback.accepts(output.content(),findings.tokens())));
   switch(outcome.state()){
    case ACCEPTED -> deliver(id,pid,policy,outcome.output(),null,selection.citations());
    case REJECTED -> deliver(id,pid,policy,null,outcome.error());
    case FAILED -> {
      if(outcome.cause()!=null)logFailure(id,"provider_generate",outcome.error(),outcome.cause());
      fail(id,outcome.error());
    }
    case ABORTED -> { /* Another terminal transition won. */ }
   }
  }catch(Exception e){logFailure(id,"execute","INTERNAL_ERROR",e);fail(id,"INTERNAL_ERROR");}
 }
 /** 只读取请求关联版本的检查结果。规则配置发布后冻结，终态任务不保留执行快照。 */
 record StaticCheck(List<String> findings,List<String> directives,List<String> tokens,List<TutoringFindings.FailedRule> rules){
  static final StaticCheck EMPTY=new StaticCheck(List.of(),List.of(),List.of(),List.of());
 }
 private StaticCheck staticContext(String assignmentId,String studentId,Integer requestRevision){
   if(disabled("static")||assignmentId==null||studentId==null||requestRevision==null)return StaticCheck.EMPTY;
  try{
    var row=db.one(STATIC_CHECK_SNAPSHOT,assignmentId,studentId,requestRevision);if(row==null)return StaticCheck.EMPTY;
    var failed=TutoringFindings.failedRules(json.read(row.get("config")),json.read(row.get("result")));
    return new StaticCheck(TutoringFindings.summarize(failed,requestRevision),TutoringFeedback.directives(failed),TutoringFeedback.tokens(failed),failed);
  }catch(RuntimeException unusable){return StaticCheck.EMPTY;}
 }
 static Set<String> parseLayers(String raw){
  if(raw==null||raw.isBlank())return Set.of();
  var layers=new HashSet<String>();
  for(var part:raw.split(",")){var name=part.trim().toLowerCase(Locale.ROOT);if(ABLATION_LAYERS.contains(name))layers.add(name);}
  return Set.copyOf(layers);
 }
 private Set<String> layers(){var value=ablationLayers;if(value==null){value=parseLayers(ablation);ablationLayers=value;}return value;}
 private boolean disabled(String layer){return layers().contains(layer);}
 private String deliveryBlocked(Map<String,Object> r,com.learningplatform.modules.courses.model.AssignmentRows.Assignment a){
  var membership=db.one(FIND_DELIVERY_MEMBERSHIP,r.get("student_id"),a.offeringId());
  if(membership==null||!"active".equals(membership.get("member_status")))return "MEMBERSHIP_REVOKED";
  if(!"active".equals(membership.get("offering_status")))return "OFFERING_ARCHIVED";
  if(!"published".equals(a.status()))return "ASSIGNMENT_ARCHIVED";return null;
 }
 private void deliver(String id,String generatedPolicyId,Map<String,Object> generatedPolicy,TutoringProvider.Output output,String error){
  deliver(id,generatedPolicyId,generatedPolicy,output,error,List.of());
 }
 /** 课程资料召回；作业未关联知识点/章节时回退到本班全部 active 讲义；失败静默返回空。 */
 private TutoringRetrieval.Selection retrieve(com.learningplatform.modules.courses.model.AssignmentRows.Assignment a,String question,String attempt){
  try{
   String query=Objects.toString(question,"")+"\n"+Objects.toString(attempt,"")+"\n"+Objects.toString(a.description(),"");
   var selection=TutoringRetrieval.select(db.list(ASSIGNMENT_RESOURCES,a.offeringId(),a.id(),a.id()),query);
   if(!selection.materials().isEmpty())return selection;
   return TutoringRetrieval.select(db.list(OFFERING_RESOURCES,a.offeringId()),query);
  }catch(RuntimeException unusable){return TutoringRetrieval.EMPTY;}
 }
 private void deliver(String id,String generatedPolicyId,Map<String,Object> generatedPolicy,TutoringProvider.Output output,String error,List<Map<String,Object>> citations){
  tx.executeWithoutResult(status->{var r=db.one(FIND_DELIVERY_REQUEST,id);if(r==null||!"running".equals(r.get("status")))return;
   var a=service.assignment((String)r.get("assignment_id"));String blocked=deliveryBlocked(r,a);if(blocked!=null){fail(id,blocked);return;}
   if(!contextService.isAuthorized((String)r.get("student_id"),a)){fail(id,"MEMBERSHIP_REVOKED");return;}
   var policy=service.currentPolicy(a);
   var deliveryScenario=scenarioResolver.resolveForStudentRequest(a,true);
   var deliveryDecision=tutorPolicyResolver.resolve(deliveryScenario,policy);
   // 无有效执行决定时不交付正文，也不生成非法的零层级 fallback。
   if(a.currentAiPolicyId()==null||!deliveryDecision.supportsAssignmentTutoring()){fail(id,"POLICY_REJECTED");return;}
   int requestedLevel=((Number)r.get("hint_level")).intValue();
   // Policy identity is checked again in the final conditional transition. A changed policy permits only fixed fallback.
   boolean changed=!Objects.equals(a.currentAiPolicyId(),generatedPolicyId);
   String reason=changed||!deliveryDecision.allowsHintLevel(requestedLevel)?"POLICY_REJECTED":error;
   if(reason==null&&(output==null||!deliveryDecision.allowsHintLevel(output.hintLevel())||!deliveryDecision.allowsMode(output.mode())))reason="POLICY_REJECTED";
   boolean fallback=reason!=null;int level=Math.min(requestedLevel,deliveryDecision.maxHintLevel());
   String nextAction=fallback?"request_teacher_help":output.nextAction();
   boolean noTeacher="request_teacher_help".equals(nextAction)&&db.count(COUNT_OFFERING_TEACHERS,a.offeringId())==0;
   if(noTeacher)nextAction="review_concept";
   String mode=fallback?"fallback":output.mode();
   String content=fallback?composerContent(r,a,level,noTeacher):output.content();
   Instant now=clock.instant();
   if(!TutoringService.time(r,"content_expires_at").isAfter(now)){fail(id,"HISTORY_EXPIRED");return;}
   var generation=r.get("generation_policy_id");Integer generationVersion=generation==null?null:((Number)db.one(FIND_GENERATION_POLICY_VERSION,generation).get("version")).intValue();
   var result=map("mode",mode,"hintLevel",level,"policyVersion",policy.get("version"),"generationPolicyVersion",generationVersion,"content",content,"nextAction",nextAction,"contentUnavailableReason",null,"citations",fallback?List.of():citations);
   int changedRows=db.update(DELIVER_REQUEST,fallback?"fallback":"completed",json.write(result),reason,reason,a.currentAiPolicyId(),now,now,now,id,a.currentAiPolicyId());
   if(changedRows!=1){fail(id,"POLICY_REJECTED");return;}
   service.addMessage((String)r.get("session_id"),id,"assistant",content,mode,level,a.currentAiPolicyId(),now);
   if(!fallback){db.update(ADVANCE_PROGRESS,TutoringService.uuid(),r.get("assignment_id"),r.get("student_id"),level,now,now,level,now);events.server((String)r.get("student_id"),a.offeringId(),a.id(),a.chapterId(),"tutoring_completed","tutoring:"+id,now);}
  });
 }
   /** v2 兜底：按请求上下文拼装引导语；拼装异常或内容不过检查时回退固定模板。 */
  private String composerContent(Map<String,Object> r,com.learningplatform.modules.courses.model.AssignmentRows.Assignment a,int level,boolean noTeacher){
   try{
     Integer revision=r.get("workspace_revision") instanceof Number n?n.intValue():null;
     var check=staticContext(a.id(),Objects.toString(r.get("student_id"),null),revision);
     boolean attemptMissing=Objects.toString(r.get("student_attempt"),"").isBlank();
     return TutoringComposer.compose(level,check.rules(),attemptMissing,noTeacher);
   }catch(RuntimeException unusable){return noTeacher?TutoringSafety.SELF_STUDY_TEMPLATE:TutoringSafety.TEMPLATE;}
  }
  private static List<String> redactEach(List<String> values){var out=new ArrayList<String>();for(var value:values)out.add(TutoringSafety.redact(value,true));return out;}
/** Exception messages, causes and stack traces may contain provider bodies or credentials. */
 private static void logFailure(String id,String stage,String code,Exception error){
  LOG.warn("Tutoring failure requestId={} stage={} code={} exceptionType={}",id,stage,code,error.getClass().getName());
 }
 private void fail(String id,String code){db.update(FAIL_REQUEST,code,clock.instant(),clock.instant(),id);}
}
