package com.learningplatform.modules.tutoring.service;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.security.CsrfTokenService;
import com.learningplatform.modules.auth.service.DatabaseSessionService;
import com.learningplatform.modules.courses.service.AssignmentService;
import com.learningplatform.modules.courses.service.CourseService;
import com.learningplatform.modules.learner.ai.*;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;
import static com.learningplatform.modules.tutoring.service.TutoringJson.map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters",
        "AI_WORKER_ENABLED=false","AI_STUDENT_HOME_ENABLED=true","AI_STUDENT_HOME_DATA_APPROVED=true",
        "AI_COURSE_LEARNING_ENABLED=true","AI_COURSE_MATERIAL_APPROVED=true",
        "AI_DAILY_USER_LIMIT=3","AI_MINUTE_LIMIT=3"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(StudentHomeLearningIntegrationIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class StudentHomeLearningIntegrationIT {
    static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
    @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("home_ai_it").withUsername("homeqa").withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
    @DynamicPropertySource static void data(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);
    }
    @Autowired JdbcTemplate jdbc;@Autowired CourseService courses;@Autowired AssignmentService assignments;
    @Autowired AiFacade ai;@Autowired GeneralAiWorker worker;@MockitoSpyBean AiGeneralStore store;
    @Autowired TutoringService tutoring;@Autowired TutoringWorker legacyWorker;@Autowired FakeProvider provider;
    @Autowired MockMvc mvc;@Autowired DatabaseSessionService auth;@Autowired CsrfTokenService csrf;
    @Autowired PasswordEncoder passwords;
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    final AiScopeRef home=new AiScopeRef("studentHome",null,null);
    UserDTO student,teacher,other,emptyUser;String term,course,own,foreign,revoked,archived,pending,progress,late,exact,done;

    @BeforeEach void seed(){
        provider.calls=0;provider.last=null;provider.bad=false;provider.onCall=null;provider.available=true;
        student=user("student");teacher=user("teacher");other=user("student");emptyUser=user("student");
        for(var u:List.of(student,teacher,other,emptyUser))jdbc.update(
                "INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
                u.id(),u.username(),u.displayName(),json.writeValueAsString(u.roles()),ts(NOW),ts(NOW));
        term=id();course=id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term,"合成学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course,id(),"QA","TEST_COURSE","COURSE_DESCRIPTION_PRIVATE",teacher.id(),ts(NOW),ts(NOW));
        own=offering("HOME_OWN_COURSE",student);foreign=offering("FOREIGN_COURSE",other);
        revoked=offering("REVOKED_COURSE",student);archived=offering("ARCHIVED_COURSE",student);
        pending=task(own,"HOME_PENDING",true,NOW.plusSeconds(7200));
        progress=task(own,"HOME_PROGRESS",true,NOW.plusSeconds(3600));save(progress);
        late=task(own,"HOME_LATE",true,NOW.plusSeconds(100));
        jdbc.update("UPDATE assignments SET due_at=? WHERE id=?",ts(NOW.minusSeconds(60)),late);
        exact=task(own,"HOME_EXACT",true,NOW.plusSeconds(100));
        jdbc.update("UPDATE assignments SET due_at=? WHERE id=?",ts(NOW),exact);
        done=task(own,"DONE_TITLE",true,NOW.plusSeconds(6000));save(done);
        assignments.submitAssignment(student,done,Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it");
        task(own,"DRAFT_TITLE",false,NOW.plusSeconds(9000));
        String archivedTask=task(own,"ARCHIVED_TITLE",true,NOW.plusSeconds(9000));
        assignments.archiveAssignment(teacher,archivedTask,"it");
        task(foreign,"FOREIGN_TASK",true,NOW.plusSeconds(300));
        task(revoked,"REVOKED_TASK",true,NOW.plusSeconds(300));revoke(revoked,student);
        task(archived,"ARCHIVED_COURSE_TASK",true,NOW.plusSeconds(300));courses.archiveOffering(teacher,archived,"it");
    }
    private String offering(String title,UserDTO member){
        String o=courses.createOffering(teacher,Map.of("courseId",course,"termId",term,
                "title",title,"groupName",title,"progressUnit","chapter"),"it").id();
        var invite=courses.createInvite(teacher,o,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",5),"it");
        courses.enroll(member,Map.of("inviteCode",invite.inviteCode()),"it");return o;
    }
    private String task(String offering,String title,boolean publish,Instant due){
        var b=map("chapterId",null,"title",title,"description","PRIVATE_TASK_DESCRIPTION","estimatedMinutes",30,
                "type","text","isRequired",true,"dueAt",due.toString(),"lateUntil",null,"allowResubmit",true,"maxAttempts",3,"maxScore",100,
                "requirements",List.of("PRIVATE_REQUIREMENT"),"rubric",List.of(map("criterionId","analysis","title","分析","description","PRIVATE_RUBRIC","maxScore",100)),
                "initialFiles",List.of(map("path","answer.md","content","")),"knowledgePointIds",List.of());
        String id=assignments.createAssignment(teacher,offering,b,"it").id();
        if(publish)assignments.publishAssignment(teacher,id,"it");return id;
    }
    private void save(String id){assignments.saveWorkspace(student,id,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","PRIVATE_WORKSPACE_BODY")),"activeFile","answer.md"),"it");}
    private void revoke(String offering,UserDTO u){jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,u.id());}
    private Map<String,Object> scope(AiScopeRef ref){return map("scopeType",ref.scopeType(),"objectId",ref.objectId(),"offeringId",ref.offeringId());}
    private String create(UserDTO owner,AiScopeRef ref){return (String)ai.create(owner,Map.of("scopeRef",scope(ref))).get("conversationRef");}
    private String send(UserDTO owner,String c,String action,String text){return (String)ai.send(owner,c,Map.of("action",action,"message",text)).get("requestRef");}
    private String complete(UserDTO owner,String c){String r=send(owner,c,"plan","建议我的安排");worker.execute(raw(r));return r;}
    private String raw(String ref){assertThat(ref).startsWith("general:");return ref.substring(8);}
    private String material(){return String.join("\n",provider.last.publicMaterials());}
    private String errorCode(String r){return (String)((Map<?,?>)ai.request(student,r).get("error")).get("code");}
    private int assistantCount(String r){return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND role='assistant'",Integer.class,raw(r));}
    private void error(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
    @Test void generalChatUsesOnlyThisStudentsSelectedConversation() {
        var chat = new AiScopeRef("studentChat", null, null);
        assertThat(ai.capabilities(student, chat)).containsEntry("enabled", true).containsEntry("allowedActions", List.of("ask"));
        error(() -> ai.capabilities(teacher, chat), "FORBIDDEN");
        assertThatThrownBy(() -> new AiScopeRef("studentChat", own, null)).isInstanceOf(BusinessException.class);
        String conversation = create(student, chat);
        String first = send(student, conversation, "ask", "解释层叠顺序");
        worker.execute(raw(first));
        assertThat(ai.request(student, first)).containsEntry("status", "completed");
        assertThat(provider.last.publicMaterials()).isEmpty();
        assertThat(provider.last.history()).isEmpty();
        error(() -> ai.messages(other, conversation, 1, 20), "NOT_FOUND");

        String followup = send(student, conversation, "ask", "举个例子");
        worker.execute(raw(followup));
        assertThat(ai.request(student, followup)).containsEntry("status", "completed");
        assertThat(provider.last.publicMaterials()).isEmpty();
        assertThat(provider.last.history()).anyMatch(line -> line.contains("解释层叠顺序"));
        String separate = send(student, create(student, chat), "ask", "什么是语义标签");
        worker.execute(raw(separate));
        assertThat(ai.request(student, separate)).containsEntry("status", "completed");
        assertThat(provider.last.history()).isEmpty();
    }

    @Test void narrowCurrentSnapshotAndDeadlineBoundary(){
        var cap=ai.capabilities(student,home);assertThat(cap).containsEntry("enabled",true).containsEntry("allowedActions",List.of("ask","plan"));
        String c=create(student,home),r=complete(student,c);
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(provider.last.generalLearning()).isTrue();assertThat(provider.last.history()).isEmpty();
        assertThat(material()).contains("HOME_OWN_COURSE","HOME_PENDING","HOME_PROGRESS","HOME_EXACT","HOME_LATE","进行中","未开始","+08:00")
            .doesNotContain("FOREIGN","REVOKED","ARCHIVED","DRAFT","DONE_TITLE","PRIVATE","DESCRIPTION",student.id(),pending,own);
        var exactLine=provider.last.publicMaterials().stream().filter(t->t.contains("HOME_EXACT")).findFirst().orElseThrow();
        var lateLine=provider.last.publicMaterials().stream().filter(t->t.contains("HOME_LATE")).findFirst().orElseThrow();
        assertThat(exactLine).doesNotContain("已过截止");assertThat(lateLine).contains("已过截止");
        assertThat(provider.last.publicMaterials().stream().filter(t->t.startsWith("待完成：")).count()).isEqualTo(4L);
        assertThat(provider.last.learnerGuidance()).isNull();assertThat(provider.last.workspace()).isNull();
        assertThat(((Map<?,?>)ai.request(student,r).get("result")).get("citations")).isEqualTo(List.of());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())).isZero();
    }
    @Test void providerSnapshotIsBoundedAndSorted(){
        for(int i=0;i<7;i++)task(own,"EXTRA_"+i,true,NOW.plusSeconds(1000+i));
        complete(student,create(student,home));
        var tasks=provider.last.publicMaterials().stream().filter(t->t.startsWith("待完成：")).toList();
        assertThat(tasks).hasSize(6);assertThat(tasks.getFirst()).contains("HOME_LATE");assertThat(tasks.get(1)).contains("HOME_EXACT");
        assertThat(tasks.getLast()).contains("EXTRA_3");
    }
    @Test void ownerIsolationAndEmptyAccount(){
        String c=create(student,home),r=complete(student,c);
        error(()->ai.messages(other,c,1,20),"NOT_FOUND");error(()->ai.request(other,r),"NOT_FOUND");
        error(()->ai.capabilities(teacher,home),"FORBIDDEN");
        complete(other,create(other,home));assertThat(material()).contains("FOREIGN_TASK").doesNotContain("HOME_PENDING");
        String empty=complete(emptyUser,create(emptyUser,home));
        assertThat(ai.request(emptyUser,empty)).containsEntry("status","completed");
        assertThat(material()).contains("未找到可见","未找到尚未提交").doesNotContain("FOREIGN","HOME_");
    }
    @Test void sameScopePendingAcrossConversationsAndActualSharedGlobalBudget(){
        String c=create(student,home),second=create(student,home),r=send(student,c,"ask","首页问题");
        error(()->send(student,second,"plan","重复"),"AI_REQUEST_IN_PROGRESS");
        worker.execute(raw(r));
        String courseC=create(student,new AiScopeRef("courseOffering",own,null));
        String courseR=send(student,courseC,"explain","课程问题");worker.execute(raw(courseR));
        tutoring.updatePolicy(teacher,pending,TutoringRulesTest.policy());
        String session=(String)tutoring.create(student,Map.of("assignmentId",pending)).get("id");
        String legacy=(String)tutoring.send(student,session,Map.of("action","ask","content","旧作业")).get("tutoringRequestId");
        legacyWorker.execute(legacy);
        error(()->send(student,second,"ask","第四问"),"RATE_LIMITED");
        assertThat(provider.calls).isEqualTo(3);
    }
    @Test void concurrentHomeRequestsAcceptExactlyOne()throws Exception{
        String a=create(student,home),b=create(student,home);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<String> one=()->{gate.await();try{send(student,a,"ask","甲");return "accepted";}catch(BusinessException e){return e.getCode();}};
            Callable<String> two=()->{gate.await();try{send(student,b,"plan","乙");return "accepted";}catch(BusinessException e){return e.getCode();}};
            var x=pool.submit(one);var y=pool.submit(two);gate.countDown();
            assertThat(List.of(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("accepted","AI_REQUEST_IN_PROGRESS");
        }
    }
    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void concurrentGeneralAndLegacyAdmissionShareLastGlobalSlot(boolean dailyBoundary)throws Exception{
        String homeC=create(student,home),first=complete(student,homeC);
        String courseC=create(student,new AiScopeRef("courseOffering",own,null));
        String second=send(student,courseC,"explain","课程问题");worker.execute(raw(second));
        assertThat(ai.request(student,first)).containsEntry("status","completed");
        assertThat(ai.request(student,second)).containsEntry("status","completed");
        if(dailyBoundary){
            // Move the two real, completed requests outside the minute window but within this Shanghai day.
            // Thus only the daily budget, not the minute budget, can reject the second contender.
            assertThat(jdbc.update("UPDATE ai_requests SET created_at=? WHERE owner_user_id=? AND id IN (?,?)",
                    ts(NOW.minusSeconds(120)),student.id(),raw(first),raw(second))).isEqualTo(2);
        }
        tutoring.updatePolicy(teacher,pending,TutoringRulesTest.policy());
        String legacyC=(String)tutoring.create(student,Map.of("assignmentId",pending)).get("id");
        assertThat(totalRequests(student)).isEqualTo(2L);
        var start=new CountDownLatch(1);var ready=new CountDownLatch(2);
        try(var pool=Executors.newFixedThreadPool(2)){
            var general=pool.submit(()->attemptAdmission(ready,start,()->send(student,homeC,"ask","首页建议")));
            var legacy=pool.submit(()->attemptAdmission(ready,start,()->tutoring.send(student,legacyC,
                    Map.of("action","ask","content","作业提示"))));
            try{
                assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();
                start.countDown();
                assertThat(List.of(general.get(20,TimeUnit.SECONDS),legacy.get(20,TimeUnit.SECONDS)))
                        .containsExactlyInAnyOrder("accepted","RATE_LIMITED:"+(dailyBoundary?"daily":"minute"));
            }finally{start.countDown();}
        }
        assertThat(totalRequests(student)).isEqualTo(3L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_requests WHERE owner_user_id=? AND status='queued'",
                Long.class,student.id())+jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=? AND status='queued'",
                Long.class,student.id())).isEqualTo(1L);
        assertThat(provider.calls).isEqualTo(2); // Admission alone never calls a Provider.
    }
    private String attemptAdmission(CountDownLatch ready,CountDownLatch start,Runnable send)throws InterruptedException{
        ready.countDown();
        if(!start.await(10,TimeUnit.SECONDS))throw new IllegalStateException("admission start timeout");
        try{send.run();return "accepted";}
        catch(BusinessException e){return e.getCode()+":"+e.getDetails().get("scope");}
    }
    private long totalRequests(UserDTO owner){
        return jdbc.queryForObject("SELECT COUNT(*) FROM ai_requests WHERE owner_user_id=?",Long.class,owner.id())
                +jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Long.class,owner.id());
    }
    @Test void revokedMembershipBeforeNextRequestDoesNotResendHistoricalSummary(){
        String c=create(student,home);complete(student,c);assertThat(material()).contains("HOME_PENDING");
        revoke(own,student);String r=complete(student,c);
        assertThat(ai.request(student,r)).containsEntry("status","completed");assertThat(material()).doesNotContain("HOME_PENDING","HOME_OWN_COURSE");
        assertThat(provider.last.history()).isEmpty();assertThat(ai.messages(student,c,1,20).get("total")).isEqualTo(4L);
    }
    @Test void changedMembershipOrTaskDuringProviderDiscardsResult(){
        String c=create(student,home),r=send(student,c,"plan","开始计划");
        provider.onCall=()->assignments.submitAssignment(student,progress,Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it");
        worker.execute(raw(r));assertThat(errorCode(r)).isEqualTo("POLICY_REJECTED");assertThat(assistantCount(r)).isZero();
        String next=send(student,c,"plan","再次计划");provider.onCall=()->revoke(own,student);
        worker.execute(raw(next));assertThat(errorCode(next)).isEqualTo("POLICY_REJECTED");assertThat(assistantCount(next)).isZero();
    }
    @Test void finalDeliverySerializesWithSubmissionAndFirstWorkspaceSave()throws Exception{
        String c=create(student,home),r=send(student,c,"plan","并发验证");
        var inside=new CountDownLatch(1);var release=new CountDownLatch(1);var started=new CountDownLatch(2);
        doAnswer(invocation->{
            inside.countDown();
            if(!release.await(20,TimeUnit.SECONDS))throw new IllegalStateException("test delivery release timeout");
            return invocation.callRealMethod();
        }).when(store).deliverReviewed(eq(raw(r)),anyString(),anyString(),anyString());
        try(var pool=Executors.newFixedThreadPool(3)){
            var delivery=pool.submit(()->worker.execute(raw(r)));
            try{
                assertThat(inside.await(15,TimeUnit.SECONDS)).isTrue();
                var submission=pool.submit(()->{started.countDown();return assignments.submitAssignment(student,progress,
                        Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it");});
                var firstSave=pool.submit(()->{started.countDown();save(pending);});
                assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->submission.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThatThrownBy(()->firstSave.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();
                delivery.get(20,TimeUnit.SECONDS);submission.get(20,TimeUnit.SECONDS);firstSave.get(20,TimeUnit.SECONDS);
            }finally{release.countDown();}
        }
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        String next=complete(student,c);
        assertThat(ai.request(student,next)).containsEntry("status","completed");
        assertThat(material()).doesNotContain("HOME_PROGRESS").contains("HOME_PENDING");
        assertThat(provider.last.publicMaterials().stream().filter(t->t.contains("HOME_PENDING")).findFirst().orElseThrow()).contains("状态：进行中");
    }
    @Test void disabledAccountCannotReadOrReceive(){
        String c=create(student,home),r=send(student,c,"plan","规划");
        provider.onCall=()->jdbc.update("UPDATE users SET status='disabled' WHERE id=?",student.id());worker.execute(raw(r));
        assertThat(assistantCount(r)).isZero();
        assertThat(jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r))).isEqualTo("MEMBERSHIP_REVOKED");
        error(()->ai.request(student,r),"NOT_FOUND");error(()->ai.messages(student,c,1,20),"NOT_FOUND");
    }
    @Test void boundedOutputAndExpiry(){
        String c=create(student,home);provider.bad=true;String bad=complete(student,c);
        assertThat(errorCode(bad)).isEqualTo("OUTPUT_REJECTED");assertThat(provider.calls).isEqualTo(2);assertThat(assistantCount(bad)).isZero();
        provider.bad=false;String good=complete(student,c);jdbc.update("UPDATE ai_requests SET content_expires_at=? WHERE id=?",ts(NOW),raw(good));
        assertThat(((Map<?,?>)ai.request(student,good).get("result")).get("content")).isNull();
        assertThat(store.purgeExpired()).isGreaterThanOrEqualTo(1);
    }
    @Test void homeHttpContractAndNoClientObjectOverride()throws Exception{
        String password="TestOnlyAa123!";jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
        var grant=auth.login(student.username(),password,null,"home-http");var cookie=new Cookie("lp_session",grant.token());
        String token=csrf.sessionToken(grant.id(),grant.csrfSecret()),base="/api/v1/ai";
        mvc.perform(get(base+"/capabilities").param("scopeType","studentHome").param("objectId",other.id()).cookie(cookie))
                .andExpect(status().isUnprocessableEntity());
        var cap=mvc.perform(get(base+"/capabilities").param("scopeType","studentHome").cookie(cookie)).andExpect(status().isOk()).andReturn();
        TutoringSchemaAssertions.response("Response_getAiCapabilities",cap.getResponse().getContentAsString());
        var create=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"scopeRef\":{\"scopeType\":\"studentHome\"}}"))
                .andExpect(status().isCreated()).andReturn();
        TutoringSchemaAssertions.response("Response_createAiConversation",create.getResponse().getContentAsString());
        String c=json.readTree(create.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
        var list=mvc.perform(get(base+"/conversations").param("scopeType","studentHome").cookie(cookie)).andExpect(status().isOk()).andReturn();
        TutoringSchemaAssertions.response("Response_listAiConversations",list.getResponse().getContentAsString());
        mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"explain\",\"message\":\"越界\"}"))
                .andExpect(status().isUnprocessableEntity());
        var accepted=mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"plan\",\"message\":\"安排学习\"}"))
                .andExpect(status().isAccepted()).andReturn();TutoringSchemaAssertions.response("Response_sendAiMessage",accepted.getResponse().getContentAsString());
        String r=json.readTree(accepted.getResponse().getContentAsString()).path("data").path("requestRef").asText();worker.execute(raw(r));
        var result=mvc.perform(get(base+"/requests/"+r).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("completed")).andReturn();
        TutoringSchemaAssertions.response("Response_getAiRequest",result.getResponse().getContentAsString());
        var messages=mvc.perform(get(base+"/conversations/"+c+"/messages").cookie(cookie)).andExpect(status().isOk()).andReturn();
        TutoringSchemaAssertions.response("Response_listAiMessages",messages.getResponse().getContentAsString());
    }
    static String id(){return UUID.randomUUID().toString();}
    static Timestamp ts(Instant i){return Timestamp.from(i);}
    static UserDTO user(String role){String id=id();return new UserDTO(id,role+id.substring(0,8),"测试身份",List.of(role));}
    @TestConfiguration(proxyBeanMethods=false) static class Config {
        @Bean @Primary Clock clock(){return Clock.fixed(NOW,ZoneOffset.UTC);}
        @Bean @Primary FakeProvider fake(){return new FakeProvider();}
    }
    static class FakeProvider implements TutoringProvider {
        Context last;int calls;boolean bad,available;Runnable onCall;
        public boolean available(){return available;}
        public Output generate(Context ctx){
            last=ctx;calls++;if(onCall!=null){var r=onCall;onCall=null;r.run();}
            return new Output(ctx.allowedModes().getFirst(),ctx.hintLevel(),bad?"```js code```":"请先确认最近的任务，再安排一段复习时间。","review_concept",20,10);
        }
    }
}
