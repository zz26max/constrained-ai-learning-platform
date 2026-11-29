package com.learningplatform.modules.tutoring.service;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.security.CsrfTokenService;
import com.learningplatform.modules.auth.service.DatabaseSessionService;
import com.learningplatform.modules.courses.service.CourseService;
import com.learningplatform.modules.learner.ai.AiFacade;
import com.learningplatform.modules.learner.ai.AiGeneralStore;
import com.learningplatform.modules.learner.ai.AiScopeRef;
import com.learningplatform.modules.learner.ai.GeneralAiWorker;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;
import static com.learningplatform.modules.tutoring.service.TutoringJson.map;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"AUTH_INVITE_SIGNING_KEY=test-only-invite-signing-key-at-least-32-characters",
        "AI_WORKER_ENABLED=false","AI_COURSE_LEARNING_ENABLED=true","AI_COURSE_MATERIAL_APPROVED=true"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(CourseLearningIntegrationIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class CourseLearningIntegrationIT {
    static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
    @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("course_ai_it").withUsername("course").withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
    @DynamicPropertySource static void data(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);
    }
    @Autowired JdbcTemplate jdbc;
    @Autowired CourseService courses;
    @Autowired AiFacade ai;
    @Autowired GeneralAiWorker worker;
    @Autowired AiGeneralStore store;
    @Autowired FakeProvider provider;
    @Autowired MockMvc mvc;
    @Autowired DatabaseSessionService auth;
    @Autowired CsrfTokenService csrf;
    @Autowired PasswordEncoder passwords;
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    UserDTO teacher,student,other;
    String offering,first,second,draft,resource,otherResource,draftResource,archivedResource;

    @BeforeEach void seed(){
        provider.calls=0;provider.last=null;provider.bad=false;provider.timeout=false;provider.onCall=null;provider.available=true;
        teacher=user("teacher");student=user("student");other=user("student");
        for(var u:List.of(teacher,student,other))
            jdbc.update("INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
                    u.id(),u.username(),u.displayName(),json.writeValueAsString(u.roles()),ts(NOW),ts(NOW));
        String term=id(),course=id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term,"虚构学习学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course,id(),"QA","课程验收","虚构课程",teacher.id(),ts(NOW),ts(NOW));
        offering=courses.createOffering(teacher,Map.of("courseId",course,"termId",term,"title","课程学习班",
                "groupName","一班","progressUnit","chapter"),"it").id();
        var invite=courses.createInvite(teacher,offering,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",10),"it");
        courses.enroll(student,Map.of("inviteCode",invite.inviteCode()),"it");
        first=chapter(1,"QA第一章",true);second=chapter(2,"QA第二章",true);draft=chapter(3,"QA未发布章",false);
        resource=resource(first,"QA讲义甲","VISIBLE_A 请比较概念。",1);
        archivedResource=resource(first,"QA归档讲义","ARCHIVED_MATERIAL",2);
        courses.archiveResource(teacher,archivedResource,"it");
        otherResource=resource(second,"QA讲义乙","VISIBLE_B",1);
        draftResource=resource(draft,"QA未发布讲义","DRAFT_MATERIAL",1);
    }
    private String chapter(int number,String title,boolean publish){
        String id=courses.createChapter(teacher,offering,Map.of("number",number,"title",title,"summary",title+"摘要","isRequired",true),"it").id();
        if(publish)courses.publishChapter(teacher,id,"it");return id;
    }
    private String resource(String chapter,String title,String body,int order){
        return courses.createResource(teacher,chapter,map("title",title,"type","markdown","content",body,"url",null,"order",order),"it").id();
    }
    private AiScopeRef course(){return new AiScopeRef("courseOffering",offering,null);}
    private AiScopeRef chapter(String id){return new AiScopeRef("courseChapter",id,offering);}
    private AiScopeRef resource(String id){return new AiScopeRef("courseResource",id,offering);}
    private String create(AiScopeRef ref){return (String)ai.create(student,Map.of("scopeRef",scope(ref))).get("conversationRef");}
    private Map<String,Object> scope(AiScopeRef ref){return map("scopeType",ref.scopeType(),"objectId",ref.objectId(),"offeringId",ref.offeringId());}
    private String send(String c,String action,String text){return (String)ai.send(student,c,Map.of("action",action,"message",text)).get("requestRef");}
    private String complete(String c){String r=send(c,"ask","如何理解概念？");worker.execute(raw(r));return r;}
    private Map<?,?> result(String r){return (Map<?,?>)ai.request(student,r).get("result");}
    private String raw(String ref){assertThat(ref).startsWith("general:");return ref.substring(8);}
    private void error(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
    private String errorCode(String r){return (String)((Map<?,?>)ai.request(student,r).get("error")).get("code");}
    private int messages(String r){return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND role='assistant'",Integer.class,raw(r));}

    @Test void exactScopesAndRealAuthorization(){
        assertThat(ai.capabilities(student,course())).containsEntry("enabled",true).containsEntry("allowedActions",List.of("ask","explain"));
        assertThat(ai.capabilities(student,new AiScopeRef("studentHome",null,null))).containsEntry("enabled",false);
        String a=create(course()),b=create(chapter(first)),c=create(chapter(second)),d=create(resource(resource));
        assertThat(List.of(a,b,c,d)).doesNotHaveDuplicates();
        assertThat(ai.list(student,chapter(first),1,20).get("total")).isEqualTo(1L);
        assertThat(ai.list(student,new AiScopeRef("courseChapter",first,null),1,20).get("total")).isEqualTo(1L);
        assertThat(ai.list(student,resource(otherResource),1,20).get("total")).isEqualTo(0L);
        error(()->ai.capabilities(other,course()),"NOT_FOUND");error(()->ai.capabilities(teacher,course()),"FORBIDDEN");
        error(()->ai.capabilities(student,new AiScopeRef("courseChapter",first,id())),"NOT_FOUND");
        error(()->ai.capabilities(student,chapter(draft)),"NOT_FOUND");
        error(()->ai.capabilities(student,resource(draftResource)),"NOT_FOUND");
        error(()->ai.capabilities(student,resource(archivedResource)),"NOT_FOUND");
        error(()->ai.messages(other,b,1,20),"NOT_FOUND");
    }

    @Test void courseContextIsBoundedAndNoAssignmentEvidence(){
        String c=create(chapter(first));String r=send(c,"explain","姓名：虚构甲，如何理解？");worker.execute(raw(r));
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(provider.last.generalLearning()).isTrue();
        assertThat(provider.last.question()).doesNotContain("虚构甲");
        assertThat(provider.last.publicMaterials().toString()).contains("VISIBLE_A").doesNotContain("VISIBLE_B","DRAFT_MATERIAL","ARCHIVED_MATERIAL");
        assertThat(provider.last.workspace()).isNull();assertThat(provider.last.learnerGuidance()).isNull();
        assertThat(result(r).get("hintLevel")).isNull();assertThat(result(r).get("policyVersion")).isNull();
        assertThat(result(r).get("citations")).isEqualTo(List.of(Map.of("resourceId",resource,"title","QA讲义甲")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())).isZero();
        assertThat(messages(r)).isEqualTo(1);
        worker.execute(raw(r));assertThat(provider.calls).isEqualTo(1);
        String s=send(c,"ask","接着解释");worker.execute(raw(s));
        assertThat(provider.last.history().toString()).contains("如何理解").doesNotContain("虚构甲");
    }

    @Test void sameScopePendingAndSharedOfferingBudget(){
        String a=create(chapter(first)),b=create(chapter(first)),c=create(resource(resource));
        String r=send(a,"ask","开始");error(()->send(b,"ask","重复"),"AI_REQUEST_IN_PROGRESS");
        worker.execute(raw(r));jdbc.update("UPDATE ai_requests SET created_at=? WHERE id=?",ts(NOW.minusSeconds(120)),raw(r));
        for(int i=1;i<12;i++){
            String next=complete(i%2==0?a:c);
            jdbc.update("UPDATE ai_requests SET created_at=? WHERE id=?",ts(NOW.minusSeconds(120)),raw(next));
        }
        error(()->send(create(course()),"ask","超额度"),"RATE_LIMITED");
        assertThat(provider.calls).isEqualTo(12);
    }
    @Test void concurrentSameScopeAcceptsExactlyOne()throws Exception{
        String a=create(chapter(first)),b=create(chapter(first));var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            Callable<String> one=()->{gate.await();try{send(a,"ask","甲");return "accepted";}catch(BusinessException e){return e.getCode();}};
            Callable<String> two=()->{gate.await();try{send(b,"ask","乙");return "accepted";}catch(BusinessException e){return e.getCode();}};
            var x=pool.submit(one);var y=pool.submit(two);gate.countDown();
            assertThat(List.of(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("accepted","AI_REQUEST_IN_PROGRESS");
        }
    }
    @Test void revokeBeforeProviderAndDenyAllHistory(){
        String c=create(course()),r=send(c,"ask","开始");revoke();worker.execute(raw(r));
        assertThat(provider.calls).isZero();
        assertThat(jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r))).isEqualTo("MEMBERSHIP_REVOKED");
        error(()->ai.request(student,r),"NOT_FOUND");error(()->ai.messages(student,c,1,20),"NOT_FOUND");
    }
    @Test void revokeAfterProviderDiscardsAnswer(){
        String c=create(resource(resource)),r=send(c,"ask","开始");provider.onCall=this::revoke;worker.execute(raw(r));
        assertThat(provider.calls).isEqualTo(1);assertThat(messages(r)).isZero();
        assertThat(jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r))).isEqualTo("MEMBERSHIP_REVOKED");
    }
    @Test void materialChangedDuringExecutionRejectsDelivery(){
        String c=create(resource(resource)),r=send(c,"ask","理解资料");
        provider.onCall=()->jdbc.update("UPDATE resources SET content_markdown=? WHERE id=?","新的合成讲义",resource);
        worker.execute(raw(r));assertThat(errorCode(r)).isEqualTo("POLICY_REJECTED");assertThat(messages(r)).isZero();
    }
    @Test void outputRejectionAndTimeoutAreNotSuccess(){
        String c=create(chapter(first));provider.bad=true;String r=complete(c);
        assertThat(errorCode(r)).isEqualTo("OUTPUT_REJECTED");assertThat(provider.calls).isEqualTo(2);assertThat(messages(r)).isZero();
        provider.bad=false;provider.timeout=true;String s=complete(c);
        assertThat(errorCode(s)).isEqualTo("PROVIDER_RESULT_UNKNOWN");assertThat(provider.calls).isEqualTo(3);assertThat(messages(s)).isZero();
    }
    @Test void archivedOfferingReadOnlyAndArchivedResourceNotReadable(){
        String c=create(chapter(first)),r=complete(c);courses.archiveResource(teacher,resource,"it");
        assertThat(result(r).get("citations")).isEqualTo(List.of());
        courses.archiveOffering(teacher,offering,"it");
        assertThat(ai.capabilities(student,chapter(first))).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThat(ai.messages(student,c,1,20).get("total")).isEqualTo(2L);
        error(()->send(c,"ask","新问题"),"OFFERING_ARCHIVED");error(()->ai.capabilities(student,resource(resource)),"NOT_FOUND");
    }
    @Test void expiryAndRestartRecovery(){
        String c=create(resource(resource)),r=complete(c);
        jdbc.update("UPDATE ai_requests SET content_expires_at=? WHERE id=?",ts(NOW),raw(r));
        assertThat(result(r).get("content")).isNull();assertThat(result(r).get("contentUnavailableReason")).isEqualTo("retention_expired");
        assertThat(store.purgeExpired()).isGreaterThanOrEqualTo(1);
        String next=send(c,"ask","第二问");assertThat(store.claim(raw(next))).isTrue();
        assertThat(store.reserveProviderCall(raw(next),"course-learning-v1")).isTrue();
        assertThat(store.recoverRunning()).isGreaterThanOrEqualTo(1);worker.execute(raw(next));
        assertThat(errorCode(next)).isEqualTo("PROVIDER_RESULT_UNKNOWN");assertThat(provider.calls).isEqualTo(1);
    }
    @Test void unifiedHttpContractAndNullAssignmentFields()throws Exception{
        String password="TestOnlyAa123!";jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
        var grant=auth.login(student.username(),password,null,"course-http");var cookie=new Cookie("lp_session",grant.token());
        String token=csrf.sessionToken(grant.id(),grant.csrfSecret()),base="/api/v1/ai";
        var capability=mvc.perform(get(base+"/capabilities").param("scopeType","courseResource").param("objectId",resource).cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.enabled").value(true)).andReturn();
        TutoringSchemaAssertions.response("Response_getAiCapabilities",capability.getResponse().getContentAsString());
        var create=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json")
                .content(json.writeValueAsString(Map.of("scopeRef",scope(resource(resource))))))
                .andExpect(status().isCreated()).andReturn();
        TutoringSchemaAssertions.response("Response_createAiConversation",create.getResponse().getContentAsString());
        String conversation=json.readTree(create.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
        var listed=mvc.perform(get(base+"/conversations").param("scopeType","courseResource").param("objectId",resource).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_listAiConversations",listed.getResponse().getContentAsString());
        mvc.perform(post(base+"/conversations/"+conversation+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"ask\",\"message\":\"测试\",\"workspaceRevision\":1}"))
                .andExpect(status().isUnprocessableEntity());
        var accepted=mvc.perform(post(base+"/conversations/"+conversation+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"explain\",\"message\":\"解释概念\"}"))
                .andExpect(status().isAccepted()).andReturn();TutoringSchemaAssertions.response("Response_sendAiMessage",accepted.getResponse().getContentAsString());
        String request=json.readTree(accepted.getResponse().getContentAsString()).path("data").path("requestRef").asText();worker.execute(raw(request));
        var polled=mvc.perform(get(base+"/requests/"+request).cookie(cookie)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("completed")).andReturn();
        TutoringSchemaAssertions.response("Response_getAiRequest",polled.getResponse().getContentAsString());
        var messages=mvc.perform(get(base+"/conversations/"+conversation+"/messages").cookie(cookie))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(2)).andReturn();
        TutoringSchemaAssertions.response("Response_listAiMessages",messages.getResponse().getContentAsString());
    }
    private void revoke(){jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,student.id());}
    static String id(){return UUID.randomUUID().toString();}
    static Timestamp ts(Instant i){return Timestamp.from(i);}
    static UserDTO user(String role){String id=id();return new UserDTO(id,role+id.substring(0,8),"合成验收账号",List.of(role));}
    @TestConfiguration(proxyBeanMethods=false) static class Config {
        @Bean @Primary Clock clock(){return Clock.fixed(NOW,ZoneOffset.UTC);}
        @Bean @Primary FakeProvider fake(){return new FakeProvider();}
    }
    static class FakeProvider implements TutoringProvider {
        Context last;int calls;boolean bad,timeout,available;Runnable onCall;
        public boolean available(){return available;}
        public Output generate(Context ctx)throws Exception{
            last=ctx;calls++;if(onCall!=null){var r=onCall;onCall=null;r.run();}
            if(timeout)throw new java.net.http.HttpTimeoutException("synthetic timeout");
            return new Output(ctx.allowedModes().getFirst(),ctx.hintLevel(),bad?"```js code```":"先比较两个概念，并记录你对它们的理解。","review_concept",20,10);
        }
    }
}
