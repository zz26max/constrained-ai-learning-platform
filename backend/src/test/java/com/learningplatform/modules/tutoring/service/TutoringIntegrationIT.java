package com.learningplatform.modules.tutoring.service;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.*;
import com.learningplatform.modules.learner.ai.AiScenario;
import com.learningplatform.modules.learner.ai.AiGeneralStore;
import com.learningplatform.modules.learner.ai.AiFacade;
import com.learningplatform.modules.learner.ai.AiScopeRef;
import com.learningplatform.modules.learner.ai.TutorPolicyResolver;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest(properties={"AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters","AI_WORKER_ENABLED=false"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(TutoringIntegrationIT.Config.class) @DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class TutoringIntegrationIT {
 static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
 @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11").withDatabaseName("tutoring_it").withUsername("tutor").withPassword(UUID.randomUUID().toString()).withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
 @DynamicPropertySource static void properties(DynamicPropertyRegistry r){r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);}
 @Autowired TutoringService service;@Autowired TutoringWorker worker;@Autowired TutoringQueryService query;@Autowired JdbcTemplate jdbc;@Autowired CourseService courses;@Autowired AssignmentService assignments;@Autowired FakeProvider provider;@Autowired org.springframework.transaction.PlatformTransactionManager transactions;
 @MockitoSpyBean TutorPolicyResolver policyResolver;
 @Autowired UserMapper users;
 @Autowired AiGeneralStore general;
 @Autowired AiFacade ai;
 UserDTO student,teacher;String assignment,offering,session;Map<String,Object> assignmentBody;
 @Autowired org.springframework.test.web.servlet.MockMvc mvc;
 @Autowired com.learningplatform.modules.auth.service.DatabaseSessionService authSessions;
 @Autowired com.learningplatform.modules.auth.security.CsrfTokenService csrf;
 @Autowired org.springframework.security.crypto.password.PasswordEncoder passwords;
 @BeforeEach void seed(){provider.delegate=null;provider.calls=0;provider.available=true;provider.bad=false;provider.timeout=false;provider.onCall=null;provider.last=null;
  student=user("student");teacher=user("teacher");for(var u:List.of(student,teacher))jdbc.update("INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",u.id(),u.username(),u.displayName(),"[\""+u.roles().getFirst()+"\"]",ts(NOW),ts(NOW));
  String term=id(),course=id();jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?, ?,0,?,?)",term,"测试学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
  jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",course,id(),"AI","辅导测试","虚构数据",teacher.id(),ts(NOW),ts(NOW));
  offering=courses.createOffering(teacher,Map.of("courseId",course,"termId",term,"title","AI测试班","groupName","一班","progressUnit","chapter"),"it").id();
  var invite=courses.createInvite(teacher,offering,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",10),"it");courses.enroll(student,Map.of("inviteCode",invite.inviteCode()),"it");
  var body=new HashMap<String,Object>();body.put("chapterId",null);body.put("title","问题分析");body.put("description","解释布局");body.put("estimatedMinutes",30);body.put("type","text");body.put("isRequired",true);body.put("dueAt",NOW.plusSeconds(80000).toString());body.put("lateUntil",null);body.put("allowResubmit",true);body.put("maxAttempts",3);body.put("maxScore",100);body.put("requirements",List.of("解释"));body.put("rubric",List.of(Map.of("criterionId","analysis","title","分析","description","概念解释","maxScore",100)));body.put("initialFiles",List.of(Map.of("path","answer.md","content","")));body.put("knowledgePointIds",List.of());
  assignmentBody=body;assignment=assignments.createAssignment(teacher,offering,body,"it").id();assignments.publishAssignment(teacher,assignment,"it");service.updatePolicy(teacher,assignment,policy(0));session=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");
 }
 Map<String,Object> policy(int version){var p=TutoringRulesTest.policy();p.put("baseVersion",version);return p;}
 String send(String action,String content,String attempt){var b=new HashMap<String,Object>();b.put("action",action);b.put("content",content);if(attempt!=null)b.put("studentAttempt",attempt);return (String)service.send(student,session,b).get("tutoringRequestId");}
 String complete(){String r=send("ask","如何分析布局",null);worker.execute(r);TutoringSchemaAssertions.response("Response_getTutoringRequest",tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build().writeValueAsString(Map.of("data",service.request(student,r),"requestId","it")));return r;}
 @Test void completesAtomicallyAndSharesAcrossSessions(){String r=complete();assertThat(service.request(student,r).get("status")).isEqualTo("completed");assertThat(provider.calls).isEqualTo(1);assertThat(((Map<?,?>)service.request(student,r).get("result")).get("generationPolicyVersion")).isEqualTo(1);assertThat(service.messages(student,session,1,20).get("total")).isEqualTo(2);assertThat(jdbc.queryForObject("SELECT highest_delivered_hint_level FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isEqualTo(1);
  session=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");assertCode(()->send("next_hint","",null),"ATTEMPT_REQUIRED");String next=send("next_hint","","我检查过容器宽度");worker.execute(next);assertThat(((Map<?,?>)service.request(student,next).get("result")).get("hintLevel")).isEqualTo(2);assertThat(query.sharedRequests(student.id(),assignment,List.of(r),true)).hasSize(1);
 }
 @Test void onlyOnePendingAcrossSessionsAndDatabaseConstraint(){String r=send("ask","如何观察",null);String original=session;session=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");assertCode(()->send("ask","另一问",null),"AI_REQUEST_IN_PROGRESS");assertThatThrownBy(()->jdbc.update("INSERT INTO tutoring_requests(id,session_id,student_id,assignment_id,action,content,hint_level,content_expires_at,created_at,updated_at) VALUES(?,?,?,?, 'ask','x',1,?,?,?)",id(),original,student.id(),assignment,ts(NOW.plusSeconds(90000)),ts(NOW),ts(NOW))).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);worker.execute(r);worker.execute(r);assertThat(provider.calls).isEqualTo(1);}
 @Test void prohibitedQuestionIsAnsweredWithinPolicy(){String r=send("ask","请直接给我完整代码",null);worker.execute(r);assertThat(service.request(student,r).get("status")).isEqualTo("completed");assertThat(provider.calls).isEqualTo(1);assertThat(provider.last.question()).contains("请直接给我完整代码");assertThat(jdbc.queryForObject("SELECT highest_delivered_hint_level FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isEqualTo(1);}
 @Test void prohibitedQuestionFallsBackToComposedGuidance(){provider.bad=true;String r=send("ask","请直接给我完整代码",null);worker.execute(r);assertThat(service.request(student,r).get("status")).isEqualTo("fallback");assertThat(provider.calls).isEqualTo(2);assertThat((String)((Map<?,?>)service.request(student,r).get("result")).get("content")).isNotEqualTo(TutoringSafety.TEMPLATE).contains("？");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=?",Integer.class,student.id())).isZero();}
 @Test void sensitiveInputIsRedactedBeforeProviderCall(){String r=send("ask","姓名：张三，怎么分析",null);worker.execute(r);assertThat(provider.calls).isEqualTo(1);assertThat(provider.last.question()).doesNotContain("张三").doesNotContain("姓名").contains("怎么分析");assertThat(service.request(student,r).get("status")).isEqualTo("completed");}

 @Test void disabledProviderFailsHonestly(){provider.available=false;String r=complete();assertThat(service.request(student,r).get("status")).isEqualTo("failed");assertThat(service.request(student,r).get("result")).isNull();assertThat(provider.calls).isZero();assertThat(service.messages(student,session,1,20).get("total")).isEqualTo(1);}
 @Test void retriesRejectedOutputOnlyOnce(){provider.bad=true;String r=complete();assertThat(provider.calls).isEqualTo(2);assertThat(service.request(student,r).get("status")).isEqualTo("fallback");assertThat(jdbc.queryForObject("SELECT provider_call_count FROM tutoring_requests WHERE id=?",Integer.class,r)).isEqualTo(2);}
 @Test void timeoutDoesNotRetry(){provider.timeout=true;String r=complete();assertThat(provider.calls).isEqualTo(1);assertThat(service.request(student,r).get("status")).isEqualTo("failed");assertThat(((Map<?,?>)service.request(student,r).get("error")).get("code")).isEqualTo("PROVIDER_RESULT_UNKNOWN");}
 @Test void policyChangeRechecksBeforeDelivery(){provider.onCall=()->service.updatePolicy(teacher,assignment,policy(1));String r=complete();assertThat(service.request(student,r).get("status")).isEqualTo("fallback");var result=(Map<?,?>)service.request(student,r).get("result");assertThat(result.get("policyVersion")).isEqualTo(2);assertThat(result.get("generationPolicyVersion")).isEqualTo(1);}
 @Test void archiveWhileRunningDiscardsGeneratedAnswer(){provider.onCall=()->jdbc.update("UPDATE assignments SET status='archived' WHERE id=?",assignment);String r=complete();assertThat(service.request(student,r).get("status")).isEqualTo("failed");assertThat(service.messages(student,session,1,20).get("total")).isEqualTo(1);}
 @Test void membershipRevocationDiscardsGeneratedAnswer(){provider.onCall=()->jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,student.id());String r=send("ask","如何分析",null);worker.execute(r);assertThat(jdbc.queryForObject("SELECT error_code FROM tutoring_requests WHERE id=?",String.class,r)).isEqualTo("MEMBERSHIP_REVOKED");}
 @Test void expiryIsEnforcedBeforePhysicalPurge(){String r=complete();jdbc.update("UPDATE tutoring_requests SET content_expires_at=? WHERE id=?",ts(NOW),r);var result=(Map<?,?>)service.request(student,r).get("result");assertThat(result.get("content")).isNull();assertThat(result.get("contentUnavailableReason")).isEqualTo("retention_expired");assertCode(()->query.sharedRequests(student.id(),assignment,List.of(r),true),"VALIDATION_ERROR");assertThat(query.sharedRequests(student.id(),assignment,List.of(r),false).getFirst().get("content")).isNull();worker.purgeExpired();assertThat(jdbc.queryForObject("SELECT content FROM tutoring_requests WHERE id=?",String.class,r)).isNull();String next=send("next_hint","","我观察过布局");worker.execute(next);assertThat(((Map<?,?>)service.request(student,next).get("error")).get("code")).isEqualTo("HISTORY_EXPIRED");}
 @Test void startupRecoveryReleasesSlotAndLateWorkCannotOverwrite(){String r=send("ask","如何观察",null);jdbc.update("UPDATE tutoring_requests SET status='running' WHERE id=?",r);assertThat(worker.recoverRunning()).isGreaterThanOrEqualTo(1);worker.execute(r);assertThat(service.request(student,r).get("status")).isEqualTo("failed");assertThat(provider.calls).isZero();assertThat(send("ask","再问一次",null)).isNotEqualTo(r);}
 @Test void budgetsAndReadOwnershipAreEnforced(){complete();complete();complete();assertCode(()->send("ask","第四问",null),"RATE_LIMITED");var stranger=user("student");assertCode(()->service.messages(stranger,session,1,20),"NOT_FOUND");assertCode(()->service.updatePolicy(teacher,assignment,policy(0)),"AI_POLICY_VERSION_CONFLICT");}
 @Test void policyForeignKeysRejectCrossAssignmentAndRequestMessageSessionMismatch(){String r=complete();String second=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");assertThatThrownBy(()->jdbc.update("INSERT INTO tutoring_messages(id,session_id,tutoring_request_id,sequence,role,content,created_at) VALUES(?,?,?,1,'student','x',?)",id(),second,r,ts(NOW))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);}
 @Test void tightenedQueuedPolicyNeverGeneratesAtOldLevel(){complete();String r=send("next_hint","","检查过容器宽度");var p=policy(1);p.put("maxHintLevel",1);service.updatePolicy(teacher,assignment,p);int calls=provider.calls;worker.execute(r);assertThat(provider.calls).isEqualTo(calls);assertThat(service.request(student,r).get("status")).isEqualTo("fallback");assertThat(((Map<?,?>)service.request(student,r).get("result")).get("hintLevel")).isEqualTo(1);}
 @Test void tightenedAttemptGateRejectsQueuedRequest(){String r=send("ask","如何分析",null);var p=policy(1);p.put("requireAttemptFromLevel",1);service.updatePolicy(teacher,assignment,p);worker.execute(r);assertThat(provider.calls).isZero();assertThat(service.request(student,r).get("status")).isEqualTo("fallback");}
 @Test void disabledQueuedActionNeverCallsProvider(){String r=send("concept","",null);var p=policy(1);p.put("allowedActions",List.of("ask"));service.updatePolicy(teacher,assignment,p);worker.execute(r);assertThat(provider.calls).isZero();assertThat(service.request(student,r).get("status")).isEqualTo("fallback");}
 @Test void queuedWorkspaceSnapshotDoesNotFollowLaterSave(){assignments.saveWorkspace(student,assignment,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","first version")),"activeFile","answer.md"),"it");String r=(String)service.send(student,session,Map.of("action","ask","content","如何观察","workspaceRevision",1)).get("tutoringRequestId");assignments.saveWorkspace(student,assignment,Map.of("baseRevision",1,"files",List.of(Map.of("path","answer.md","content","later version")),"activeFile","answer.md"),"it");worker.execute(r);assertThat(provider.last.workspace()).contains("first version").doesNotContain("later version");}
 @Test void completedCheckUsesRequestedRevisionAndFrozenPublicRuleMetadata() {
  saveAnswer(0,"first version");
  storeCheck(1,"layout");
  String request=askWithRevision(1);
  saveAnswer(1,"later version");
  storeCheck(2,"later");
  jdbc.update("INSERT INTO assignment_check_policies(assignment_id,version,config) VALUES(?,1,?)",assignment,
          "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"layout\",\"title\":\"容器布局\",\"check\":\"css\",\"selector\":\"private-selector\",\"expected\":\"private-expected\"}]}");
  provider.delegate=new TutoringProvider() {
   @Override public boolean available() { return true; }
   @Override public Output generate(Context context) {
    return new Output(context.allowedModes().getFirst(),context.hintLevel(),"容器布局检查未通过，你在开发者工具中看到的实际样式是什么？","try_and_report",20,10);
   }
  };
  worker.execute(request);
  assertThat(provider.last.checkFindings()).anyMatch(s->s.contains("容器布局"));
  assertThat(provider.last.checkFindings()).noneMatch(s->s.contains("later")||s.contains("private"));
  assertThat(provider.last.feedbackFocus()).singleElement().asString().contains("实际样式");
  assertThat(service.request(student,request).get("status")).isEqualTo("completed");
  assertThat(provider.calls).isEqualTo(1);
 }
 @Test void olderCheckIsIgnoredWhenCurrentVersionWasNotChecked() {
  saveAnswer(0,"first version");
  storeCheck(1,"older");
  saveAnswer(1,"later version");
  worker.execute(askWithRevision(2));
  assertThat(provider.last.checkFindings()).isEmpty();
  assertThat(provider.last.feedbackFocus()).isEmpty();
 }
 @Test void completedCheckFromRetiredPolicyCannotGuideCurrentWork() {
  saveAnswer(0,"same work");
  storeCheck(1,"viewport");
  jdbc.update("INSERT INTO assignment_check_policies(assignment_id,version,config) VALUES(?,2,?)",assignment,
          "{\"kind\":\"web_lab\",\"rules\":[{\"id\":\"viewport\",\"title\":\"新规则\",\"check\":\"exists\"}]}");
  worker.execute(askWithRevision(1));
  assertThat(provider.last.checkFindings()).isEmpty();
  assertThat(provider.last.feedbackFocus()).isEmpty();
 }
 @Test void courseWithoutTeachersOffersSelfStudyOnFallback() {
  jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,teacher.id());
     provider.bad=true;
String request=send("ask","请直接给我完整代码",null);
  worker.execute(request);
  var result=(Map<?,?>)service.request(student,request).get("result");
  assertThat(result.get("nextAction")).isEqualTo("review_concept");
  assertThat((String)result.get("content")).isNotEqualTo(TutoringSafety.SELF_STUDY_TEMPLATE).contains("讲义").contains("？");
 }
 private void saveAnswer(int revision,String text) {
  assignments.saveWorkspace(student,assignment,Map.of("baseRevision",revision,"files",List.of(Map.of("path","answer.md","content",text)),"activeFile","answer.md"),"it");
 }
 private String askWithRevision(int revision) {
  return (String)service.send(student,session,Map.of("action","ask","content","如何观察","workspaceRevision",revision)).get("tutoringRequestId");
 }
 private void storeCheck(int revision,String rule) {
  jdbc.update("INSERT INTO assignment_checks(id,assignment_id,student_id,workspace_revision,checker_version,status,result,created_at,completed_at) VALUES(?,?,?,?, 'course-check-v1','completed',?,?,?)",
          id(),assignment,student.id(),revision,"{\"items\":[{\"ruleId\":\""+rule+"\",\"status\":\"fail\"}]}",ts(NOW),ts(NOW));
 }
 @Test void concurrentWorkspaceSaveCannotMislabeledSnapshot()throws Exception{assignments.saveWorkspace(student,assignment,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","first version")),"activeFile","answer.md"),"it");var tx=new org.springframework.transaction.support.TransactionTemplate(transactions);var started=new CountDownLatch(1);try(var pool=Executors.newVirtualThreadPerTaskExecutor()){var future=new java.util.concurrent.atomic.AtomicReference<Future<String>>();tx.executeWithoutResult(t->{jdbc.queryForMap("SELECT id FROM workspaces WHERE assignment_id=? AND student_id=? FOR UPDATE",assignment,student.id());future.set(pool.submit(()->{started.countDown();try{service.send(student,session,Map.of("action","ask","content","如何观察","workspaceRevision",1));return "accepted";}catch(BusinessException e){return e.getCode();}}));try{assertThat(started.await(3,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException e){throw new RuntimeException(e);}assignments.saveWorkspace(student,assignment,Map.of("baseRevision",1,"files",List.of(Map.of("path","answer.md","content","second version")),"activeFile","answer.md"),"it");});assertThat(future.get().get(5,TimeUnit.SECONDS)).isEqualTo("WORKSPACE_CONFLICT");}assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())).isZero();}
 @Test void concurrentEnqueueHasExactlyOneWinner()throws Exception{String second=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");var start=new CountDownLatch(1);try(var pool=Executors.newVirtualThreadPerTaskExecutor()){List<Future<String>> futures=new ArrayList<>();for(String sid:List.of(session,second))futures.add(pool.submit(()->{start.await();try{return (String)service.send(student,sid,Map.of("action","ask","content","如何观察")).get("tutoringRequestId");}catch(BusinessException e){return e.getCode();}}));start.countDown();List<String> outcomes=new ArrayList<>();for(var f:futures)outcomes.add(f.get(8,TimeUnit.SECONDS));assertThat(outcomes.stream().filter("AI_REQUEST_IN_PROGRESS"::equals).count()).isEqualTo(1);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=? AND status IN ('queued','running')",Integer.class,student.id())).isEqualTo(1);}}
 @Test void policyCompositeForeignKeysRejectCrossAssignment(){String second=assignments.createAssignment(teacher,offering,assignmentBody,"it").id();String firstPolicy=jdbc.queryForObject("SELECT current_ai_policy_id FROM assignments WHERE id=?",String.class,assignment);assertThatThrownBy(()->jdbc.update("UPDATE assignments SET current_ai_policy_id=? WHERE id=?",firstPolicy,second)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);service.updatePolicy(teacher,second,policy(0));String otherPolicy=jdbc.queryForObject("SELECT current_ai_policy_id FROM assignments WHERE id=?",String.class,second);assignments.saveWorkspace(student,assignment,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","reflection")),"activeFile","answer.md"),"it");var submission=assignments.submitAssignment(student,assignment,Map.of("workspaceRevision",1,"reflection","分析空间"),"it").submission();assertThatThrownBy(()->jdbc.update("UPDATE submissions SET ai_policy_id=? WHERE id=?",otherPolicy,submission.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);}
 @Test void expiredQueuedBodyIsNeverTransmitted(){String r=send("ask","如何观察",null);jdbc.update("UPDATE tutoring_requests SET content_expires_at=? WHERE id=?",ts(NOW),r);worker.execute(r);assertThat(provider.calls).isZero();assertThat(service.request(student,r).get("status")).isEqualTo("failed");}
 @Test void configuredHttpProviderCompletesThroughAuthenticatedPolling() throws Exception {
  configuredProviderRoundTrip(200,false,"completed",null,1);
 }
 @Test void configuredHttpProviderFailureExposesNoAnswerOrUpstreamBody() throws Exception {
  configuredProviderRoundTrip(503,false,"failed","PROVIDER_UNAVAILABLE",2);
 }
 @Test void malformedProviderReplyFailsWithoutRetryOrAssistantMessage() throws Exception {
  configuredProviderRoundTrip(200,true,"failed","PROVIDER_UNAVAILABLE",1);
 }
 private void configuredProviderRoundTrip(int upstreamStatus,boolean malformed,String expectedStatus,String errorCode,int expectedCalls) throws Exception {
  var json=tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build();
  var calls=new java.util.concurrent.atomic.AtomicInteger();
  var received=new java.util.concurrent.atomic.AtomicReference<String>();
  var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
  String answer="先比较容器可用空间，再记录现象。";
  String output=json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content",answer,"nextAction","try_and_report"));
  String response=upstreamStatus!=200?"UPSTREAM_PRIVATE_DIAGNOSTIC":malformed?"not-json":json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",output))),"usage",Map.of("prompt_tokens",20,"completion_tokens",10)));
  server.createContext("/chat",exchange->{calls.incrementAndGet();received.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));byte[] bytes=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(upstreamStatus,bytes.length);try(var body=exchange.getResponseBody()){body.write(bytes);}exchange.close();});
  server.start();
  try {
   provider.delegate=new com.learningplatform.modules.tutoring.provider.ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-provider-key","test-model","");
   String password="tutoring-http-test-only-password";
   jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
   var grant=authSessions.login(student.username(),password,null,"tutoring-http");
   var cookie=new jakarta.servlet.http.Cookie("lp_session",grant.token());
   var accepted=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/tutoring/sessions/"+session+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173").header("X-CSRF-Token",csrf.sessionToken(grant.id(),grant.csrfSecret())).contentType("application/json").content("{\"action\":\"ask\",\"content\":\"如何分析布局\"}"))
    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isAccepted()).andReturn();
   String requestId=json.readTree(accepted.getResponse().getContentAsString()).path("data").path("tutoringRequestId").asText();
   worker.execute(requestId);
   var polled=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/tutoring/requests/"+requestId).cookie(cookie))
    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.status").value(expectedStatus)).andReturn();
   String body=polled.getResponse().getContentAsString();
   TutoringSchemaAssertions.response("Response_getTutoringRequest",body);
   assertThat(body).doesNotContain("UPSTREAM_PRIVATE_DIAGNOSTIC","test-only-provider-key",password);
   assertThat(calls.get()).isEqualTo(expectedCalls);
   assertThat(received.get()).contains("test-model").doesNotContain(student.id(),student.username(),grant.token());
   assertThat(jdbc.queryForObject("SELECT provider_call_count FROM tutoring_requests WHERE id=?",Integer.class,requestId)).isEqualTo(1); // HTTP 重试发生在一次 generate 内，不计入 provider_call_count
   var data=json.readTree(body).path("data");
   if(errorCode==null){
    assertThat(data.path("result").path("content").asText()).isEqualTo(answer);
    assertThat(data.path("error").isNull()).isTrue();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+requestId)).isEqualTo(1);
   } else {
    assertThat(data.path("result").isNull()).isTrue();
    assertThat(data.path("error").path("code").asText()).isEqualTo(errorCode);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_messages WHERE tutoring_request_id=? AND role='assistant'",Integer.class,requestId)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isZero();
   }
  } finally {provider.delegate=null;server.stop(0);}
 }
 static void assertCode(Runnable r,String code){assertThatThrownBy(r::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
 static String id(){return UUID.randomUUID().toString();}static java.sql.Timestamp ts(Instant i){return java.sql.Timestamp.from(i);}static UserDTO user(String role){String id=id();return new UserDTO(id,role+id.substring(0,8),"虚构测试用户",List.of(role));}
 @Test void unifiedDecisionControlsAdmissionGenerationAndFinalReview(){
  var p=policy(1);p.put("allowedModes",List.of("debug_hint"));p.put("maxHintLevel",1);service.updatePolicy(teacher,assignment,p);
  clearInvocations(policyResolver);
  String r=complete();
  assertThat(service.request(student,r).get("status")).isEqualTo("completed");
  assertThat(provider.calls).isEqualTo(1);
  assertThat(provider.last.allowedModes()).containsExactly("debug_hint");
  assertThat(provider.last.hintLevel()).isEqualTo(1);
  var result=(Map<?,?>)service.request(student,r).get("result");
  assertThat(result.get("mode")).isEqualTo("debug_hint");
  assertThat(result.get("generationPolicyVersion")).isEqualTo(2);
  assertThat(result.get("policyVersion")).isEqualTo(2);
  verify(policyResolver,times(3)).resolve(eq(AiScenario.ASSIGNMENT_TUTORING),anyMap());
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+r)).isEqualTo(1);
 }

 @Test void responseOutsideDecidedModeRetainsTwoAttemptsAndNoLearningProgress(){
  var p=policy(1);p.put("allowedModes",List.of("concept"));service.updatePolicy(teacher,assignment,p);
  provider.delegate=new TutoringProvider(){
   public boolean available(){return true;}
   public Output generate(Context context){return new Output("debug_hint",context.hintLevel(),"先比较容器空间。","try_and_report",20,10);}
  };
  clearInvocations(policyResolver);
  String r=complete();
  assertThat(provider.last.allowedModes()).containsExactly("concept");
  assertThat(provider.calls).isEqualTo(2);
  assertThat(service.request(student,r).get("status")).isEqualTo("fallback");
  assertThat(jdbc.queryForObject("SELECT fallback_reason FROM tutoring_requests WHERE id=?",String.class,r)).isEqualTo("OUTPUT_REJECTED");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+r)).isZero();
  verify(policyResolver,times(3)).resolve(eq(AiScenario.ASSIGNMENT_TUTORING),anyMap());
 }

 @Test void finalDecisionRechecksChangedPolicyAndKeepsGenerationReviewVersionsSeparate(){
  provider.onCall=()->{var p=policy(1);p.put("allowedModes",List.of("guided_question"));service.updatePolicy(teacher,assignment,p);};
  clearInvocations(policyResolver);
  String r=complete();
  assertThat(provider.calls).isEqualTo(1);
  assertThat(service.request(student,r).get("status")).isEqualTo("fallback");
  var result=(Map<?,?>)service.request(student,r).get("result");
  assertThat(result.get("generationPolicyVersion")).isEqualTo(1);
  assertThat(result.get("policyVersion")).isEqualTo(2);
  assertThat(result.get("content")).isNotEqualTo("先比较容器可用空间，再记录现象。");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE id=? AND generation_policy_id<>review_policy_id AND review_policy_id IS NOT NULL",Integer.class,r)).isEqualTo(1);
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+r)).isZero();
  verify(policyResolver,times(3)).resolve(eq(AiScenario.ASSIGNMENT_TUTORING),anyMap());
 }

 @Test void disabledPolicyBeforeFinalReviewDoesNotDeliverOrAdvance(){
  provider.onCall=()->{var p=policy(1);p.put("enabled",false);service.updatePolicy(teacher,assignment,p);};
  clearInvocations(policyResolver);
  String r=complete();
  var request=service.request(student,r);
  assertThat(provider.calls).isEqualTo(1);
  assertThat(request.get("status")).isEqualTo("failed");
  assertThat(request.get("result")).isNull();
  assertThat(((Map<?,?>)request.get("error")).get("code")).isEqualTo("POLICY_REJECTED");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_messages WHERE tutoring_request_id=? AND role='assistant'",Integer.class,r)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+r)).isZero();
  verify(policyResolver,times(3)).resolve(eq(AiScenario.ASSIGNMENT_TUTORING),anyMap());
 }

 @Test void currentLearnerRulesGuideOnlyTheAuthorizedStudentWithoutSendingEvidenceDetails(){
  String point=courses.createKnowledgePoint(teacher,offering,Map.of("title","容器布局","description","基础布局概念","order",1),"it").id();
  var linkedBody=new HashMap<>(assignmentBody);linkedBody.put("knowledgePointIds",List.of(point));linkedBody.put("title","先前练习");
  String prior=assignments.createAssignment(teacher,offering,linkedBody,"it").id();
  assignments.publishAssignment(teacher,prior,"it");
  assignments.saveWorkspace(student,prior,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","已完成分析")),"activeFile","answer.md"),"it");
  String submission=assignments.submitAssignment(student,prior,Map.of("workspaceRevision",1,"reflection","尝试布局分析"),"it").submission().id();
  var saved=assignments.saveFeedback(teacher,submission,Map.of("baseVersion",0,"score",70,
       "rubricResults",List.of(Map.of("criterionId","analysis","score",70,"comment","继续巩固")),
       "comment","仅供学生的评价说明",
       "knowledgeEvaluations",List.of(Map.of("knowledgePointId",point,"result","needs_practice","note","仅供学生的知识点评价"))),"it");
  assignments.publishFeedback(teacher,submission,Map.of("baseVersion",saved.feedback().version()),"it");
  var currentBody=new HashMap<>(linkedBody);currentBody.put("title","当前练习");
  assignment=assignments.createAssignment(teacher,offering,currentBody,"it").id();
  assignments.publishAssignment(teacher,assignment,"it");service.updatePolicy(teacher,assignment,policy(0));
  session=(String)service.create(student,Map.of("assignmentId",assignment)).get("id");

  var identity=users.findActiveIdentityById(student.id()).orElseThrow();
  assertThat(identity.id()).isEqualTo(student.id());assertThat(identity.roles()).contains("student");
  assertThat(identity.username()).isNull();assertThat(identity.displayName()).isNull();
  int evidenceBefore=jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_evidence WHERE student_id=? AND offering_id=?",Integer.class,student.id(),offering);
  assertThat(evidenceBefore).isEqualTo(1);
  String r=complete();
  assertThat(service.request(student,r).get("status")).isEqualTo("completed");
  assertThat(provider.last.learnerGuidance()).isEqualTo(LearnerGuidance.FOUNDATION_REVIEW);
  assertThat(provider.last.hintLevel()).isEqualTo(1);
  var serialized=tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build().writeValueAsString(provider.last);
  assertThat(serialized).contains("FOUNDATION_REVIEW")
       .doesNotContain(student.id(),point,submission,"needs_practice","仅供学生的评价说明","仅供学生的知识点评价","experimentalModel","probability");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_evidence WHERE student_id=? AND offering_id=?",Integer.class,student.id(),offering)).isEqualTo(evidenceBefore);

  // 同一作业的另一名合法成员没有该教师评价，不能获得第一个学生的学习状态。
  var other=user("student");
  jdbc.update("INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",other.id(),other.username(),other.displayName(),"[\"student\"]",ts(NOW),ts(NOW));
  var invite=courses.createInvite(teacher,offering,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",10),"it");
  courses.enroll(other,Map.of("inviteCode",invite.inviteCode()),"it");
  String otherSession=(String)service.create(other,Map.of("assignmentId",assignment)).get("id");
  String otherRequest=(String)service.send(other,otherSession,Map.of("action","ask","content","如何观察布局")).get("tutoringRequestId");
  worker.execute(otherRequest);
  assertThat(service.request(other,otherRequest).get("status")).isEqualTo("completed");
  assertThat(provider.last.learnerGuidance()).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
 }

 @Test void queuedRequestForDisabledAccountNeverCollectsLearnerContextOrCallsProvider(){
  String r=send("ask","如何分析",null);
  jdbc.update("UPDATE users SET status='disabled' WHERE id=?",student.id());
  assertThat(users.findActiveIdentityById(student.id())).isEmpty();
  worker.execute(r);
  assertThat(provider.calls).isZero();
  assertThat(jdbc.queryForObject("SELECT status FROM tutoring_requests WHERE id=?",String.class,r)).isEqualTo("failed");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_messages WHERE tutoring_request_id=? AND role='assistant'",Integer.class,r)).isZero();
 }

 @Test void accountDisabledDuringGenerationDoesNotDeliverOrAdvance(){
  provider.onCall=()->jdbc.update("UPDATE users SET status='disabled' WHERE id=?",student.id());
  String r=send("ask","如何分析",null);
  worker.execute(r);
  assertThat(provider.calls).isEqualTo(1);
  assertThat(jdbc.queryForObject("SELECT status FROM tutoring_requests WHERE id=?",String.class,r)).isEqualTo("failed");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_messages WHERE tutoring_request_id=? AND role='assistant'",Integer.class,r)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_progress WHERE student_id=? AND assignment_id=?",Integer.class,student.id(),assignment)).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM learning_events WHERE source_event_key=?",Integer.class,"tutoring:"+r)).isZero();
 }

 @Test void unifiedHttpUsesLegacyStorageAndAllSixOperations() throws Exception {
  String password="unified-http-test-only-password";
  jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
  var grant=authSessions.login(student.username(),password,null,"ai-http");
  var cookie=new jakarta.servlet.http.Cookie("lp_session",grant.token());
  String token=csrf.sessionToken(grant.id(),grant.csrfSecret());
  var json=tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build();
  String base="/api/v1/ai";
  mvc.perform(get(base+"/capabilities").param("scopeType","studentHome"))
      .andExpect(status().isUnauthorized());
  mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
      .contentType("application/json").content("{\"scopeRef\":{\"scopeType\":\"studentHome\"}}"))
      .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("CSRF_INVALID"));
  var cap=mvc.perform(get(base+"/capabilities").param("scopeType","assignmentWork").param("objectId",assignment).cookie(cookie))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true))
      .andExpect(jsonPath("$.data.highestDeliveredHintLevel").value(0))
      .andExpect(jsonPath("$.data.requireAttemptFromLevel").value(2))
      .andExpect(jsonPath("$.data.hintQuotaExhausted").value(false)).andReturn();
  TutoringSchemaAssertions.response("Response_getAiCapabilities",cap.getResponse().getContentAsString());
  String scope=json.writeValueAsString(Map.of("scopeRef",Map.of("scopeType","assignmentWork","objectId",assignment)));
  var created=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
      .header("X-CSRF-Token",token).contentType("application/json").content(scope))
      .andExpect(status().isCreated()).andReturn();
  TutoringSchemaAssertions.response("Response_createAiConversation",created.getResponse().getContentAsString());
  String ref=json.readTree(created.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
  assertThat(ref).startsWith("legacy:");
  var listed=mvc.perform(get(base+"/conversations").param("scopeType","assignmentWork").param("objectId",assignment).cookie(cookie))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2)).andReturn();
  TutoringSchemaAssertions.response("Response_listAiConversations",listed.getResponse().getContentAsString());
  var accepted=mvc.perform(post(base+"/conversations/"+ref+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
      .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"ask\",\"message\":\"如何分析布局\"}"))
      .andExpect(status().isAccepted()).andReturn();
  TutoringSchemaAssertions.response("Response_sendAiMessage",accepted.getResponse().getContentAsString());
  String request=json.readTree(accepted.getResponse().getContentAsString()).path("data").path("requestRef").asText();
  String legacyId=request.substring("legacy:".length());
  assertThat(service.request(student,legacyId).get("status")).isEqualTo("queued");
  var pending=mvc.perform(post(base+"/conversations/"+ref+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
      .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"ask\",\"message\":\"再观察\"}"))
      .andExpect(status().isConflict()).andExpect(jsonPath("$.error.details.pendingRequestRef").value(request)).andReturn();
  TutoringSchemaAssertions.response("Failure_AiUnifiedPending",pending.getResponse().getContentAsString());
  worker.execute(legacyId);
  var polled=mvc.perform(get(base+"/requests/"+request).cookie(cookie))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("completed")).andReturn();
  TutoringSchemaAssertions.response("Response_getAiRequest",polled.getResponse().getContentAsString());
  var afterDelivery=mvc.perform(get(base+"/capabilities").param("scopeType","assignmentWork").param("objectId",assignment).cookie(cookie))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.highestDeliveredHintLevel").value(1)).andReturn();
  TutoringSchemaAssertions.response("Response_getAiCapabilities",afterDelivery.getResponse().getContentAsString());
  var messages=mvc.perform(get(base+"/conversations/"+ref+"/messages").cookie(cookie))
      .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2)).andExpect(jsonPath("$.data.items[0].role").value("user")).andReturn();
  TutoringSchemaAssertions.response("Response_listAiMessages",messages.getResponse().getContentAsString());
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_requests WHERE owner_user_id=?",Integer.class,student.id())).isZero();
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())).isEqualTo(1);
  assertThat(provider.calls).isEqualTo(1);
 }

 @Test void unifiedDisabledScenesAndLegacyHistoryAreSeparated() {
  for(var scope:List.of(new AiScopeRef("studentHome",null,null), new AiScopeRef("courseOffering",offering,null),
      new AiScopeRef("courseChapter",id(),offering),new AiScopeRef("courseResource",id(),offering),
      new AiScopeRef("publishedReview",id(),null),new AiScopeRef("studentRecords",offering,null),new AiScopeRef("studentRecordsSummary",null,null))) {
   assertThat(ai.capabilities(student,scope)).containsEntry("enabled",false).containsEntry("historyAvailable",false);
   assertCode(()->ai.list(student,scope,1,20),"AI_DISABLED");
  }
  assertThat(ai.capabilities(teacher,new AiScopeRef("teacherOfferingAnalytics",offering,null))).containsEntry("enabled",false);
  assertCode(()->ai.create(student,Map.of("scopeRef",Map.of("scopeType","studentHome"))),"AI_DISABLED");
  var assignmentScope=new AiScopeRef("assignmentWork",assignment,null);
  assertCode(()->ai.capabilities(teacher,assignmentScope),"FORBIDDEN");
  assertCode(()->ai.messages(user("student"),"legacy:"+session,1,20),"NOT_FOUND");
  var changed=policy(1);changed.put("enabled",false);service.updatePolicy(teacher,assignment,changed);
  assertThat(ai.capabilities(student,assignmentScope)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
  assertThat(ai.list(student,assignmentScope,1,20)).containsEntry("total",1);
  assertCode(()->ai.send(student,"legacy:"+session,Map.of("action","ask","message","如何分析")),"AI_DISABLED");
  assertThat(provider.calls).isZero();
 }

 @Test void generalStoreEnforcesOwnershipLifecycleAndExpiration() {
  var scope=new AiGeneralStore.Scope(AiScenario.LEARNING_HOME,"studentHome",null,null,null,null);
  String c=general.create(student.id(),scope);
  String second=general.create(student.id(),scope);
  String r=general.enqueue(student.id(),c,"ask","测试存储");
  assertThatThrownBy(()->jdbc.update("""
      INSERT INTO ai_requests(id,conversation_id,owner_user_id,scope_key,action,content_expires_at,created_at,updated_at)
      VALUES(?,?,?,'LEARNING_HOME','ask',?,?,?)
      """,id(),c,teacher.id(),ts(NOW.plusSeconds(90)),ts(NOW),ts(NOW)))
      .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
  assertThatThrownBy(()->jdbc.update("""
      INSERT INTO ai_requests(id,conversation_id,owner_user_id,scope_key,action,content_expires_at,created_at,updated_at)
      VALUES(?,?,?,'LEARNING_HOME','ask',?,?,?)
      """,id(),second,student.id(),ts(NOW.plusSeconds(90)),ts(NOW),ts(NOW)))
      .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
  assertCode(()->general.enqueue(student.id(),second,"ask","另一问"),"AI_REQUEST_IN_PROGRESS");
  assertCode(()->general.messages(teacher.id(),c),"NOT_FOUND");
  assertThat(general.claim(r)).isTrue();
  assertThat(general.claim(r)).isFalse();
  assertThat(general.reserveProviderCall(r,"rules-v1")).isTrue();
  general.recordUsage(r,20,10);
  assertThat(general.reserveProviderCall(r,"rules-v1")).isTrue();
  general.recordUsage(r,40,15);
  assertThat(general.reserveProviderCall(r,"rules-v1")).isFalse();
  assertThat(jdbc.queryForObject("SELECT input_tokens FROM ai_requests WHERE id=?",Integer.class,r)).isEqualTo(60);
  assertThat(jdbc.queryForObject("SELECT output_tokens FROM ai_requests WHERE id=?",Integer.class,r)).isEqualTo(25);
  assertThat(general.deliverReviewed(r,"rules-v1","测试审核结果","[]")).isTrue();
  assertThat(general.deliverReviewed(r,"rules-v1","重复","[]")).isFalse();
  assertThat(general.messages(student.id(),c)).hasSize(2);
  jdbc.update("UPDATE ai_requests SET content_expires_at=? WHERE id=?",ts(NOW),r);
  assertThat(general.messages(student.id(),c)).allSatisfy(m->{
   assertThat(m.get("content")).isNull();assertThat(m.get("citations")).isNull();
   assertThat(m.get("content_unavailable_reason")).isEqualTo("retention_expired");
  });
  assertThat(general.purgeExpired()).isGreaterThanOrEqualTo(1);
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND (content IS NOT NULL OR citations IS NOT NULL)",Integer.class,r)).isZero();
  assertThat(jdbc.queryForObject("SELECT status FROM ai_requests WHERE id=?",String.class,r)).isEqualTo("completed");
 }

 @Test void generalRunningExpiryReleasesSlotAndRejectsLateDelivery() {
  var s=new AiGeneralStore.Scope(AiScenario.LEARNING_HOME,"studentHome",null,null,null,null);
  String c=general.create(student.id(),s);
  String r=general.enqueue(student.id(),c,"ask","测试过期");
  assertThat(general.claim(r)).isTrue();
  assertThat(general.reserveProviderCall(r,"rules-v1")).isTrue();
  jdbc.update("UPDATE ai_requests SET content_expires_at=? WHERE id=?",ts(NOW),r);
  general.purgeExpired();
  assertThat(general.deliverReviewed(r,"rules-v1","迟到的正文","[]")).isFalse();
  assertThat(jdbc.queryForObject("SELECT status FROM ai_requests WHERE id=?",String.class,r)).isEqualTo("failed");
  assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND content IS NOT NULL",Integer.class,r)).isZero();
  assertThat(general.enqueue(student.id(),c,"ask","新的提问")).isNotEqualTo(r);
 }

 @Test void generalChargedFailureCountsInLegacyBudget() {
  String c=general.create(student.id(),new AiGeneralStore.Scope(AiScenario.LEARNING_HOME,"studentHome",null,null,null,null));
  String r=general.enqueue(student.id(),c,"ask","测试用量");
  assertThat(general.claim(r)).isTrue();
  assertThat(general.reserveProviderCall(r,"rules-v1")).isTrue();
  assertThat(general.fail(r,"OUTPUT_REJECTED")).isTrue();
  complete();complete();
  assertCode(()->send("ask","超出全局次数",null),"RATE_LIMITED");
 }

 @Test void generalAndLegacyConcurrentAdmissionShareFinalMinuteSlot() throws Exception {
  complete();complete();
  String c=general.create(student.id(),new AiGeneralStore.Scope(AiScenario.LEARNING_HOME,"studentHome",null,null,null,null));
  var start=new CountDownLatch(1);
  try(var pool=Executors.newFixedThreadPool(2)) {
   Callable<String> legacy=()->{start.await();try{send("ask","旧入口",null);return "accepted";}catch(BusinessException e){return e.getCode();}};
   Callable<String> other=()->{start.await();try{general.enqueue(student.id(),c,"ask","新存储");return "accepted";}catch(BusinessException e){return e.getCode();}};
   var a=pool.submit(legacy);var b=pool.submit(other);start.countDown();
   assertThat(List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder("accepted","RATE_LIMITED");
  }
  int total=jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())+
            jdbc.queryForObject("SELECT COUNT(*) FROM ai_requests WHERE owner_user_id=?",Integer.class,student.id());
  assertThat(total).isEqualTo(3);
 }

 @TestConfiguration(proxyBeanMethods=false) static class Config {@Bean @Primary Clock clock(){return Clock.fixed(NOW,ZoneOffset.UTC);}@Bean @Primary FakeProvider fake(){return new FakeProvider();}}
 static class FakeProvider implements TutoringProvider {TutoringProvider delegate;Context last;int calls;boolean available=true,bad,timeout;Runnable onCall;public boolean available(){return delegate!=null?delegate.available():available;}public Output generate(Context c)throws Exception{last=c;calls++;if(delegate!=null)return delegate.generate(c);if(onCall!=null){var task=onCall;onCall=null;task.run();}if(timeout)throw new java.net.http.HttpTimeoutException("test");return new Output(c.allowedModes().getFirst(),c.hintLevel(),bad?"```js code```":"先比较容器可用空间，再记录现象。","try_and_report",20,10);}}
}
