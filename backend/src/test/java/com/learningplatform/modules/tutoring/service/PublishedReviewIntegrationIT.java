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
        "AI_WORKER_ENABLED=false","AI_PUBLISHED_REVIEW_ENABLED=true","AI_PUBLISHED_REVIEW_DATA_APPROVED=true",
        "AI_STUDENT_HOME_ENABLED=true","AI_STUDENT_HOME_DATA_APPROVED=true",
        "AI_COURSE_LEARNING_ENABLED=true","AI_COURSE_MATERIAL_APPROVED=true"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(PublishedReviewIntegrationIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class PublishedReviewIntegrationIT {
    static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
    @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("review_ai_it").withUsername("reviewqa").withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
    @DynamicPropertySource static void data(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);
    }
    @Autowired JdbcTemplate jdbc;@Autowired CourseService courses;@Autowired AssignmentService assignments;
    @Autowired AiFacade ai;@Autowired GeneralAiWorker worker;@MockitoSpyBean AiGeneralStore store;
    @Autowired FakeProvider provider;@Autowired MockMvc mvc;@Autowired DatabaseSessionService auth;
    @Autowired CsrfTokenService csrf;@Autowired PasswordEncoder passwords;
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    UserDTO student,teacher,other;String term,course,offering;
    record Evaluation(String assignment,String submission,String feedback){}
    Evaluation own,second,foreign;

    @BeforeEach void seed(){
        provider.calls=0;provider.last=null;provider.bad=null;provider.onCall=null;
        student=user("student");teacher=user("teacher");other=user("student");
        for(var u:List.of(student,teacher,other))jdbc.update(
                "INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
                u.id(),u.username(),u.displayName(),json.writeValueAsString(u.roles()),ts(NOW),ts(NOW));
        term=id();course=id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term,"复盘合成学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course,id(),"QA","PRIVATE_COURSE","PRIVATE_COURSE_DESCRIPTION",teacher.id(),ts(NOW),ts(NOW));
        offering=courses.createOffering(teacher,Map.of("courseId",course,"termId",term,
                "title","PRIVATE_OFFERING","groupName","PRIVATE_GROUP","progressUnit","chapter"),"it").id();
        var invite=courses.createInvite(teacher,offering,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",5),"it");
        for(var u:List.of(student,other))courses.enroll(u,Map.of("inviteCode",invite.inviteCode()),"it");
        own=evaluation(student,"OWN_REVIEW：请整理论证。得分九十五分。评价等级为优秀。",true);
        second=evaluation(student,"SECOND_REVIEW：请回看表达。",true);
        foreign=evaluation(other,"FOREIGN_REVIEW：请重新检查。",true);
    }

    private Evaluation evaluation(UserDTO owner,String comment,boolean publish){
        String a=assignments.createAssignment(teacher,offering,map("chapterId",null,"title","PRIVATE_ASSIGNMENT_TITLE","description","PRIVATE_TASK_DESCRIPTION",
                "estimatedMinutes",30,"type","text","isRequired",true,"dueAt",NOW.plusSeconds(7200).toString(),"lateUntil",null,
                "allowResubmit",true,"maxAttempts",3,"maxScore",100,"requirements",List.of("PRIVATE_REQUIREMENTS"),
                "rubric",List.of(map("criterionId","analysis","title","论证结构","description","PRIVATE_CRITERION_DESCRIPTION","maxScore",60),
                        map("criterionId","expression","title","文字表达","description","PRIVATE_CRITERION_DESCRIPTION","maxScore",40)),
                "initialFiles",List.of(map("path","answer.md","content","")),"knowledgePointIds",List.of()),"it").id();
        assignments.publishAssignment(teacher,a,"it");
        assignments.saveWorkspace(owner,a,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","PRIVATE_WORKSPACE_BODY")),
                "activeFile","answer.md"),"it");
        String s=assignments.submitAssignment(owner,a,Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it").submission().id();
        var f=assignments.saveFeedback(teacher,s,map("baseVersion",0,"score",91,"comment",comment,
                "rubricResults",List.of(map("criterionId","analysis","score",53,"comment","RUBRIC_REVIEW：核对论证顺序。"),
                        map("criterionId","expression","score",38,"comment","作答：PRIVATE_QUOTED_ANSWER")),
                "knowledgeEvaluations",List.of()),"it").feedback().id();
        if(publish)assignments.publishFeedback(teacher,s,Map.of("baseVersion",1),"it");
        return new Evaluation(a,s,f);
    }
    private AiScopeRef scope(Evaluation e){return new AiScopeRef("publishedReview",e.feedback(),null);}
    private String create(UserDTO owner,AiScopeRef ref){return (String)ai.create(owner,Map.of("scopeRef",map("scopeType",ref.scopeType(),"objectId",ref.objectId(),"offeringId",ref.offeringId()))).get("conversationRef");}
    private String send(UserDTO owner,String c,String action,String text){return (String)ai.send(owner,c,Map.of("action",action,"message",text)).get("requestRef");}
    private String complete(UserDTO owner,String c){String r=send(owner,c,"review","请帮我复盘");worker.execute(raw(r));return r;}
    private String raw(String ref){assertThat(ref).startsWith("general:");return ref.substring(8);}
    private String material(){return String.join("\n",provider.last.publicMaterials());}
    private int assistantCount(String r){return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND role='assistant'",Integer.class,raw(r));}
    private String savedError(String r){return jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r));}
    private void error(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
    private void changeFeedback(String text){jdbc.update("UPDATE feedback SET overall_comment=?,base_version=base_version+1 WHERE id=?",text,own.feedback());}
    private void revoke(){jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,student.id());}

    @Test void currentProjectionOmitsScoresAnswersAndOtherReviews(){
        assertThat(ai.capabilities(student,scope(own))).containsEntry("enabled",true).containsEntry("allowedActions",List.of("ask","review"));
        var prior=assignments.getFeedback(student,own.feedback());
        String c=create(student,scope(own)),r=send(student,c,"ask","我的成绩是 91？如何复盘？");worker.execute(raw(r));
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(material()).contains("OWN_REVIEW","论证结构","RUBRIC_REVIEW","文字表达")
                .doesNotContain("SECOND_REVIEW","FOREIGN_REVIEW","PRIVATE_","九十五","91","53","38","得分","满分","等级","优秀",student.id(),teacher.id(),own.feedback(),own.assignment(),own.submission());
        assertThat(provider.last.question()).isEqualTo("如何复盘？");
        assertThat(provider.last.generalLearning()).isTrue();assertThat(provider.last.history()).isEmpty();
        assertThat(provider.last.workspace()).isNull();assertThat(provider.last.attempt()).isNull();assertThat(provider.last.learnerGuidance()).isNull();
        assertThat(((Map<?,?>)ai.request(student,r).get("result")).get("citations")).isEqualTo(List.of());
        assertThat(assignments.getFeedback(student,own.feedback())).isEqualTo(prior);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tutoring_requests WHERE student_id=?",Integer.class,student.id())).isZero();
    }
    @Test void draftForeignAndRoleAreRejectedBeforeContext(){
        var draft=evaluation(student,"DRAFT_PRIVATE",false);
        error(()->ai.capabilities(student,scope(draft)),"NOT_FOUND");
        error(()->create(student,scope(foreign)),"NOT_FOUND");
        error(()->ai.capabilities(teacher,scope(own)),"FORBIDDEN");
        String c=create(student,scope(own)),r=complete(student,c);
        error(()->ai.messages(other,c,1,20),"NOT_FOUND");error(()->ai.request(other,r),"NOT_FOUND");
        assertThat(provider.calls).isEqualTo(1);
        assignments.publishFeedback(teacher,draft.submission(),Map.of("baseVersion",1),"it");
        assertThat(ai.capabilities(student,scope(draft))).containsEntry("enabled",true);
        String ownOther=create(other,scope(foreign));complete(other,ownOther);assertThat(material()).contains("FOREIGN_REVIEW").doesNotContain("OWN_REVIEW");
    }
    @Test void scopesHaveIndependentPendingAndShareGlobalBudget(){
        String c=create(student,scope(own)),duplicate=create(student,scope(own)),c2=create(student,scope(second));
        String r=send(student,c,"review","复盘甲");
        error(()->send(student,duplicate,"review","重复"),"AI_REQUEST_IN_PROGRESS");
        String different=send(student,c2,"review","复盘乙");
        worker.execute(raw(r));assertThat(material()).contains("OWN_REVIEW").doesNotContain("SECOND_REVIEW");
        worker.execute(raw(different));assertThat(material()).contains("SECOND_REVIEW").doesNotContain("OWN_REVIEW");
        String home=create(student,new AiScopeRef("studentHome",null,null));String h=send(student,home,"plan","学习计划");worker.execute(raw(h));
        String courseC=create(student,new AiScopeRef("courseOffering",offering,null));
        error(()->send(student,courseC,"explain","第四问"),"RATE_LIMITED");
        assertThat(provider.calls).isEqualTo(3);
    }
    @Test void correctedFeedbackDoesNotResendEarlierReviewHistory(){
        String c=create(student,scope(own));complete(student,c);assertThat(material()).contains("OWN_REVIEW");
        // Test-only model of a future privileged correction; no production correction API is introduced.
        changeFeedback("CORRECTED_REVIEW：关注推理过程。");
        String r=complete(student,c);assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(material()).contains("CORRECTED_REVIEW").doesNotContain("OWN_REVIEW");
        assertThat(provider.last.history()).isEmpty();assertThat(ai.messages(student,c,1,20)).containsEntry("total",4L);
    }
    @Test void contextOrMembershipChangeDuringProviderPreventsDelivery(){
        String c=create(student,scope(own)),r=send(student,c,"review","复盘");
        provider.onCall=()->changeFeedback("CHANGED_REVIEW：核对表达。");worker.execute(raw(r));
        assertThat(savedError(r)).isEqualTo("POLICY_REJECTED");assertThat(assistantCount(r)).isZero();
        String next=send(student,c,"review","再次复盘");provider.onCall=this::revoke;worker.execute(raw(next));
        assertThat(savedError(next)).isEqualTo("MEMBERSHIP_REVOKED");assertThat(assistantCount(next)).isZero();
        error(()->ai.request(student,next),"NOT_FOUND");error(()->ai.messages(student,c,1,20),"NOT_FOUND");
    }
    @Test void deliveryLocksCurrentReviewUntilCommit()throws Exception{
        String c=create(student,scope(own)),r=send(student,c,"review","并发复盘");
        var inside=new CountDownLatch(1);var release=new CountDownLatch(1);var started=new CountDownLatch(1);
        doAnswer(invocation->{inside.countDown();
            if(!release.await(20,TimeUnit.SECONDS))throw new IllegalStateException("test delivery release timeout");
            return invocation.callRealMethod();
        }).when(store).deliverReviewed(eq(raw(r)),anyString(),anyString(),anyString());
        try(var pool=Executors.newFixedThreadPool(2)){
            var delivery=pool.submit(()->worker.execute(raw(r)));
            try{
                assertThat(inside.await(15,TimeUnit.SECONDS)).isTrue();
                var correction=pool.submit(()->{started.countDown();changeFeedback("NEW_REVIEW：请梳理表达。");});
                assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->correction.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();delivery.get(20,TimeUnit.SECONDS);correction.get(20,TimeUnit.SECONDS);
            }finally{release.countDown();}
        }
        assertThat(ai.request(student,r)).containsEntry("status","completed");assertThat(assistantCount(r)).isEqualTo(1);
        complete(student,c);assertThat(material()).contains("NEW_REVIEW").doesNotContain("OWN_REVIEW");
    }
    @Test void archivedAssignmentMayReviewButArchivedOfferingIsReadOnly(){
        String c=create(student,scope(own));
        assignments.archiveAssignment(teacher,own.assignment(),"it");
        String r=complete(student,c);assertThat(ai.request(student,r)).containsEntry("status","completed");
        courses.archiveOffering(teacher,offering,"it");
        assertThat(ai.capabilities(student,scope(own))).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(ai.messages(student,c,1,20)).containsEntry("total",2L);
        error(()->create(student,scope(own)),"OFFERING_ARCHIVED");
        error(()->send(student,c,"review","归档后"),"OFFERING_ARCHIVED");assertThat(provider.calls).isEqualTo(1);
    }
    @Test void gradeOrCodeOutputIsRejectedAndExpiredHistoryIsHidden(){
        String c=create(student,scope(own));provider.bad="你得到九十五分。";String r=complete(student,c);
        assertThat(savedError(r)).isEqualTo("OUTPUT_REJECTED");assertThat(provider.calls).isEqualTo(2);assertThat(assistantCount(r)).isZero();
        provider.bad="```js code```";String code=complete(student,c);
        assertThat(savedError(code)).isEqualTo("OUTPUT_REJECTED");assertThat(assistantCount(code)).isZero();
        provider.bad=null;String good=complete(student,c);
        jdbc.update("UPDATE ai_requests SET content_expires_at=? WHERE id=?",ts(NOW),raw(good));
        assertThat(((Map<?,?>)ai.request(student,good).get("result")).get("content")).isNull();
    }
    @Test void allSixHttpContractsAndScopeObjectOverride()throws Exception{
        String password="TestOnlyAa123!";jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
        var grant=auth.login(student.username(),password,null,"review-http");var cookie=new Cookie("lp_session",grant.token());
        String token=csrf.sessionToken(grant.id(),grant.csrfSecret()),base="/api/v1/ai";
        mvc.perform(get(base+"/capabilities").param("scopeType","publishedReview").param("objectId",foreign.feedback()).cookie(cookie))
                .andExpect(status().isNotFound());
        mvc.perform(get(base+"/capabilities").param("scopeType","publishedReview").param("objectId",own.feedback()).param("offeringId",offering).cookie(cookie))
                .andExpect(status().isUnprocessableEntity());
        var cap=mvc.perform(get(base+"/capabilities").param("scopeType","publishedReview").param("objectId",own.feedback()).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_getAiCapabilities",cap.getResponse().getContentAsString());
        var created=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content(json.writeValueAsString(map("scopeRef",map("scopeType","publishedReview","objectId",own.feedback())))))
                .andExpect(status().isCreated()).andReturn();TutoringSchemaAssertions.response("Response_createAiConversation",created.getResponse().getContentAsString());
        String c=json.readTree(created.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
        var list=mvc.perform(get(base+"/conversations").param("scopeType","publishedReview").param("objectId",own.feedback()).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_listAiConversations",list.getResponse().getContentAsString());
        mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"review\",\"message\":\"复盘\",\"studentAttempt\":\"不允许\"}"))
                .andExpect(status().isUnprocessableEntity());
        var accepted=mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"review\",\"message\":\"复盘\"}"))
                .andExpect(status().isAccepted()).andReturn();TutoringSchemaAssertions.response("Response_sendAiMessage",accepted.getResponse().getContentAsString());
        String r=json.readTree(accepted.getResponse().getContentAsString()).path("data").path("requestRef").asText();worker.execute(raw(r));
        var result=mvc.perform(get(base+"/requests/"+r).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("completed")).andReturn();
        TutoringSchemaAssertions.response("Response_getAiRequest",result.getResponse().getContentAsString());
        var messages=mvc.perform(get(base+"/conversations/"+c+"/messages").cookie(cookie)).andExpect(status().isOk()).andReturn();
        TutoringSchemaAssertions.response("Response_listAiMessages",messages.getResponse().getContentAsString());
    }
    static String id(){return UUID.randomUUID().toString();}
    static Timestamp ts(Instant i){return Timestamp.from(i);}
    static UserDTO user(String role){String id=id();return new UserDTO(id,role+id.substring(0,8),"PRIVATE_DISPLAY",List.of(role));}
    @TestConfiguration(proxyBeanMethods=false) static class Config {
        @Bean @Primary Clock clock(){return Clock.fixed(NOW,ZoneOffset.UTC);}
        @Bean @Primary FakeProvider fake(){return new FakeProvider();}
    }
    static class FakeProvider implements TutoringProvider {
        Context last;int calls;String bad;Runnable onCall;
        public boolean available(){return true;}
        public Output generate(Context ctx){
            last=ctx;calls++;if(onCall!=null){var r=onCall;onCall=null;r.run();}
            return new Output(ctx.allowedModes().getFirst(),ctx.hintLevel(),bad==null?"请先梳理论证顺序，再写下一个自查问题。":bad,"review_concept",20,10);
        }
    }
}
