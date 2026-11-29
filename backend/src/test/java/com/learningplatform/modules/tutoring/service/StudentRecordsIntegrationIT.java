package com.learningplatform.modules.tutoring.service;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.security.CsrfTokenService;
import com.learningplatform.modules.auth.service.DatabaseSessionService;
import com.learningplatform.modules.courses.service.AssignmentService;
import com.learningplatform.modules.courses.service.CourseService;
import com.learningplatform.modules.courses.service.DashboardService;
import com.learningplatform.modules.analytics.service.KnowledgeService;
import com.learningplatform.modules.learner.ai.*;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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
        "AI_WORKER_ENABLED=false","AI_STUDENT_RECORDS_ENABLED=true","AI_STUDENT_RECORDS_DATA_APPROVED=true",
        "AI_STUDENT_HOME_ENABLED=true","AI_STUDENT_HOME_DATA_APPROVED=true",
        "AI_COURSE_LEARNING_ENABLED=true","AI_COURSE_MATERIAL_APPROVED=true"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(StudentRecordsIntegrationIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class StudentRecordsIntegrationIT {
    static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
    @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("records_ai_it").withUsername("recordsqa").withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
    @DynamicPropertySource static void data(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);
    }
    @Autowired JdbcTemplate jdbc;@Autowired CourseService courses;@Autowired AssignmentService assignments;
    @Autowired DashboardService dashboard;@Autowired KnowledgeService knowledge;
    @Autowired AiFacade ai;@Autowired GeneralAiWorker worker;@MockitoSpyBean AiGeneralStore store;
    @Autowired FakeProvider provider;@Autowired MockMvc mvc;@Autowired DatabaseSessionService auth;
    @Autowired CsrfTokenService csrf;@Autowired PasswordEncoder passwords;
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    UserDTO student,teacher,other;String term,course,own,foreign,need,learning,empty,pending;
    record Evaluation(String assignment,String submission,String feedback){}
    Evaluation reviewed;
    final AiScopeRef summary=new AiScopeRef("studentRecordsSummary",null,null);

    @BeforeEach void seed(){
        provider.calls=0;provider.last=null;provider.bad=null;provider.onCall=null;
        student=user("student");teacher=user("teacher");other=user("student");
        for(var u:List.of(student,teacher,other))jdbc.update(
                "INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
                u.id(),u.username(),u.displayName(),json.writeValueAsString(u.roles()),ts(NOW),ts(NOW));
        term=id();course=id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term,"学习记录合成学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course,id(),"QA","PRIVATE_COURSE","PRIVATE_COURSE_DESC",teacher.id(),ts(NOW),ts(NOW));
        own=offering("PRIVATE_OWN_OFFERING",student);foreign=offering("PRIVATE_FOREIGN_OFFERING",other);
        need=point(own,"RECORD_NEEDS",null,1);
        learning=point(own,"RECORD_LEARNING",null,2);
        empty=point(own,"RECORD_EMPTY",null,3);
        point(foreign,"FOREIGN_POINT",null,1);
        reviewed=evaluation(own,student,need,"needs_practice",true);
        save(student,task(own,learning));
        pending=task(own,need);
    }
    private String offering(String title,UserDTO member){
        String o=courses.createOffering(teacher,Map.of("courseId",course,"termId",term,
                "title",title,"groupName",title,"progressUnit","chapter"),"it").id();
        var invite=courses.createInvite(teacher,o,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",5),"it");
        courses.enroll(member,Map.of("inviteCode",invite.inviteCode()),"it");return o;
    }
    private String point(String offering,String title,String chapter,int order){
        return courses.createKnowledgePoint(teacher,offering,map("chapterId",chapter,"title",title,
                "description","PRIVATE_KNOWLEDGE_DESCRIPTION","order",order),"it").id();
    }
    private String task(String offering,String point){
        String a=assignments.createAssignment(teacher,offering,map("chapterId",null,"title","PRIVATE_ASSIGNMENT_TITLE","description","PRIVATE_TASK_DESCRIPTION",
                "estimatedMinutes",30,"type","text","isRequired",true,"dueAt",NOW.plusSeconds(7200).toString(),"lateUntil",null,
                "allowResubmit",true,"maxAttempts",3,"maxScore",100,"requirements",List.of("PRIVATE_REQUIREMENTS"),
                "rubric",List.of(map("criterionId","analysis","title","PRIVATE_RUBRIC_TITLE","description","PRIVATE_RUBRIC_DESCRIPTION","maxScore",100)),
                "initialFiles",List.of(map("path","answer.md","content","")),"knowledgePointIds",List.of(point)),"it").id();
        assignments.publishAssignment(teacher,a,"it");return a;
    }
    private void save(UserDTO owner,String a){assignments.saveWorkspace(owner,a,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","PRIVATE_WORKSPACE_BODY")),
            "activeFile","answer.md"),"it");}
    private Evaluation evaluation(String offering,UserDTO owner,String point,String result,boolean publish){
        String a=task(offering,point);save(owner,a);
        String s=assignments.submitAssignment(owner,a,Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it").submission().id();
        var f=assignments.saveFeedback(teacher,s,map("baseVersion",0,"score",91,"comment","PRIVATE_FEEDBACK",
                "rubricResults",List.of(map("criterionId","analysis","score",91,"comment","PRIVATE_RUBRIC_COMMENT")),
                "knowledgeEvaluations",List.of(map("knowledgePointId",point,"result",result,"note","PRIVATE_EVIDENCE_NOTE"))),"it").feedback().id();
        if(publish)assignments.publishFeedback(teacher,s,Map.of("baseVersion",1),"it");
        return new Evaluation(a,s,f);
    }
    private AiScopeRef scope(String offering){return new AiScopeRef("studentRecords",offering,null);}
    private String create(UserDTO owner,AiScopeRef ref){return (String)ai.create(owner,Map.of("scopeRef",map("scopeType",ref.scopeType(),"objectId",ref.objectId(),"offeringId",ref.offeringId()))).get("conversationRef");}
    private String send(UserDTO owner,String c,String action,String text){return (String)ai.send(owner,c,Map.of("action",action,"message",text)).get("requestRef");}
    private String complete(UserDTO owner,String c){String r=send(owner,c,"interpret","请解释我的学习记录");worker.execute(raw(r));return r;}
    private String raw(String ref){assertThat(ref).startsWith("general:");return ref.substring(8);}
    private String material(){return String.join("\n",provider.last.publicMaterials());}
    private int assistantCount(String r){return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND role='assistant'",Integer.class,raw(r));}
    private String savedError(String r){return jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r));}
    private int evidenceCount(){return jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_evidence WHERE student_id=?",Integer.class,student.id());}
    private void error(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
    private void revoke(String offering){jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",offering,student.id());}

    @Test void usesActualKnowledgeV2LabelsAndRecommendationWithoutRawInputs(){
        String chapter=courses.createChapter(teacher,own,Map.of("number",1,"title","PRIVATE_DRAFT_CHAPTER","summary","","isRequired",true),"it").id();
        point(own,"DRAFT_POINT",chapter,4);
        String mastered=point(own,"RECORD_MASTERED",null,5);
        evaluation(own,student,mastered,"meets_expectation",true);evaluation(own,student,mastered,"meets_expectation",true);
        var official=dashboard.getLearningRecords(student,own);
        var slim=knowledge.assistantSummary(student.id(),own);
        assertThat(slim.points()).contains(new KnowledgeService.AssistantPoint("RECORD_NEEDS","needs_practice","fresh"),
                new KnowledgeService.AssistantPoint("RECORD_LEARNING","learning","none"),
                new KnowledgeService.AssistantPoint("RECORD_EMPTY","insufficient_evidence","none"),
                new KnowledgeService.AssistantPoint("RECORD_MASTERED","basically_mastered","fresh"));
        for(var p:slim.points()){
            var row=official.knowledgeEvidence().stream().map(x->(Map<?,?>)x).filter(x->p.title().equals(x.get("title"))).findFirst().orElseThrow();
            assertThat(p.state()).isEqualTo(row.get("assessmentState"));assertThat(p.freshness()).isEqualTo(row.get("freshness"));
        }
        assertThat(slim.recommendation().reason()).isEqualTo(((Map<?,?>)official.nextRecommendation()).get("reason"));
        int before=evidenceCount();String c=create(student,scope(own)),r=send(student,c,"ask","成绩是 91？如何复习？");worker.execute(raw(r));
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        assertThat(material()).contains("RECORD_NEEDS；平台状态：需要练习；证据时效：较新","RECORD_LEARNING；平台状态：学习中",
                "RECORD_EMPTY；平台状态：证据不足","RECORD_MASTERED；平台状态：基本掌握","平台复习建议：RECORD_NEEDS",slim.recommendation().reason())
                .doesNotContain("PRIVATE_","FOREIGN_POINT","DRAFT_POINT",student.id(),teacher.id(),own,need,reviewed.feedback(),reviewed.submission(),pending,"91");
        assertThat(provider.last.question()).isEqualTo("如何复习？");
        assertThat(provider.last.history()).isEmpty();assertThat(provider.last.workspace()).isNull();
        assertThat(provider.last.learnerGuidance()).isNull();assertThat(evidenceCount()).isEqualTo(before);
        assertThat(((Map<?,?>)ai.request(student,r).get("result")).get("citations")).isEqualTo(List.of());
        assertThat((String)((Map<?,?>)ai.request(student,r).get("result")).get("content"))
                .contains("平台当前规则摘要（非 AI 判断）","RECORD_NEEDS；平台状态：需要练习","RECORD_MASTERED；平台状态：基本掌握","AI 复习指导：");
    }
    @Test void freshnessAndDeadlineUseExistingInclusiveRules(){
        jdbc.update("UPDATE knowledge_evidence SET occurred_at=? WHERE feedback_id=?",ts(NOW.minus(90,ChronoUnit.DAYS)),reviewed.feedback());
        jdbc.update("UPDATE assignments SET due_at=? WHERE id=?",ts(NOW),pending);
        String c=create(student,scope(own));complete(student,c);
        assertThat(material()).contains("RECORD_NEEDS；平台状态：需要练习；证据时效：较新","建议完成关联任务");
        assertThat(((Map<?,?>)((Map<?,?>)dashboard.getLearningRecords(student,own).nextRecommendation()).get("target")).get("id")).isEqualTo(pending);
        jdbc.update("UPDATE knowledge_evidence SET occurred_at=? WHERE feedback_id=?",ts(NOW.minus(90,ChronoUnit.DAYS).minus(1,ChronoUnit.MICROS)),reviewed.feedback());
        jdbc.update("UPDATE assignments SET due_at=? WHERE id=?",ts(NOW.minus(1,ChronoUnit.MICROS)),pending);
        complete(student,c);assertThat(material()).contains("RECORD_NEEDS；平台状态：需要练习；证据时效：历史证据（超过九十天）","当前展示历史证据","返回课程");
        assertThat(provider.last.history()).isEmpty();
    }
    @Test void summaryIsOwnerOnlyAndBoundedAcrossVisibleCourses(){
        String second=offering("PRIVATE_SECOND",student);point(second,"SECOND_POINT",null,1);
        String archived=offering("PRIVATE_ARCHIVED",student);point(archived,"ARCHIVED_POINT",null,1);courses.archiveOffering(teacher,archived,"it");
        String revoked=offering("PRIVATE_REVOKED",student);point(revoked,"REVOKED_POINT",null,1);revoke(revoked);
        String c=create(student,summary),r=complete(student,c);
        assertThat(material()).contains("RECORD_NEEDS","SECOND_POINT").doesNotContain("FOREIGN_POINT","ARCHIVED_POINT","REVOKED_POINT","PRIVATE_");
        error(()->create(student,scope(foreign)),"NOT_FOUND");error(()->create(student,scope(revoked)),"NOT_FOUND");
        error(()->ai.messages(other,c,1,20),"NOT_FOUND");error(()->ai.request(other,r),"NOT_FOUND");
        error(()->ai.capabilities(teacher,summary),"FORBIDDEN");
        for(int i=0;i<5;i++){String o=offering("PRIVATE_EXTRA",student);point(o,"EXTRA_POINT",null,1);}
        for(int i=0;i<8;i++)point(own,"EXTRA_KP_"+i,null,4+i);
        // Membership-set changes fail closed for retained summaries; a new conversation takes the current scope.
        error(()->ai.messages(student,c,1,20),"NOT_FOUND");
        complete(student,create(student,summary));
        assertThat(provider.last.publicMaterials().stream().filter(t->t.startsWith("课程分组")).count()).isEqualTo(4);
        assertThat(provider.last.publicMaterials().stream().filter(t->t.startsWith("知识点：")).count()).isLessThanOrEqualTo(24);
    }
    @Test void summaryAndOfferingHaveIndependentScopesAndSharedQuota(){
        String a=create(student,scope(own)),b=create(student,scope(own)),s=create(student,summary);
        String r=send(student,a,"suggest","复习建议");error(()->send(student,b,"ask","重复"),"AI_REQUEST_IN_PROGRESS");
        String all=send(student,s,"interpret","解释总览");worker.execute(raw(r));worker.execute(raw(all));
        String h=create(student,new AiScopeRef("studentHome",null,null));worker.execute(raw(send(student,h,"plan","规划")));
        String courseC=create(student,new AiScopeRef("courseOffering",own,null));
        error(()->send(student,courseC,"explain","第四问"),"RATE_LIMITED");
        assertThat(provider.calls).isEqualTo(3);
    }
    @Test void teacherPublicationAndRevocationDuringProviderPreventDelivery(){
        var draft=evaluation(own,student,empty,"needs_practice",false);
        String c=create(student,scope(own)),r=send(student,c,"interpret","解释");
        provider.onCall=()->assignments.publishFeedback(teacher,draft.submission(),Map.of("baseVersion",1),"it");worker.execute(raw(r));
        assertThat(savedError(r)).isEqualTo("POLICY_REJECTED");assertThat(assistantCount(r)).isZero();
        String next=send(student,c,"suggest","再次解释");provider.onCall=()->revoke(own);worker.execute(raw(next));
        assertThat(savedError(next)).isEqualTo("MEMBERSHIP_REVOKED");assertThat(assistantCount(next)).isZero();
        error(()->ai.request(student,next),"NOT_FOUND");error(()->ai.messages(student,c,1,20),"NOT_FOUND");
    }
    @Test void finalDeliverySerializesWithTeacherPublicationAndFirstSave()throws Exception{
        var draft=evaluation(own,student,empty,"needs_practice",false);
        String p=point(own,"RECORD_NEW_LEARNING",null,4),first=task(own,p);
        String c=create(student,scope(own)),r=send(student,c,"interpret","并发解释");
        var inside=new CountDownLatch(1);var release=new CountDownLatch(1);var started=new CountDownLatch(2);
        doAnswer(invocation->{inside.countDown();
            if(!release.await(20,TimeUnit.SECONDS))throw new IllegalStateException("test delivery release timeout");
            return invocation.callRealMethod();
        }).when(store).deliverReviewed(eq(raw(r)),anyString(),anyString(),anyString());
        try(var pool=Executors.newFixedThreadPool(3)){
            var delivery=pool.submit(()->worker.execute(raw(r)));
            try{
                assertThat(inside.await(15,TimeUnit.SECONDS)).isTrue();
                var publish=pool.submit(()->{started.countDown();return assignments.publishFeedback(teacher,draft.submission(),Map.of("baseVersion",1),"it");});
                var save=pool.submit(()->{started.countDown();save(student,first);});
                assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->publish.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThatThrownBy(()->save.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();delivery.get(20,TimeUnit.SECONDS);publish.get(20,TimeUnit.SECONDS);save.get(20,TimeUnit.SECONDS);
            }finally{release.countDown();}
        }
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        complete(student,c);assertThat(material()).contains("RECORD_EMPTY；平台状态：需要练习","RECORD_NEW_LEARNING；平台状态：学习中");
    }
    @Test void archivedOfferingHistoryOnlyAndSummaryDropsIt(){
        String c=create(student,scope(own)),r=complete(student,c),s=create(student,summary);
        complete(student,s);assertThat(material()).contains("RECORD_NEEDS");
        courses.archiveOffering(teacher,own,"it");
        assertThat(ai.capabilities(student,scope(own))).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        error(()->send(student,c,"interpret","归档后"),"OFFERING_ARCHIVED");
        complete(student,s);assertThat(material()).doesNotContain("RECORD_NEEDS").contains("未找到本人可见");
        assertThat(provider.last.history()).isEmpty();
    }
    @Test void revokedSummaryHistoryIsNotReadableThroughAnyContentEntry(){
        String s=create(student,summary),r=complete(student,s);
        assertThat(ai.request(student,r)).containsEntry("status","completed");
        revoke(own);
        error(()->ai.request(student,r),"NOT_FOUND");
        error(()->ai.messages(student,s,1,20),"NOT_FOUND");
        error(()->send(student,s,"suggest","继续"),"NOT_FOUND");
        String latest=complete(student,create(student,summary));
        assertThat(ai.request(student,latest)).containsEntry("status","completed");
        assertThat(material()).doesNotContain("RECORD_NEEDS").contains("未找到本人可见");
    }
    @Test void rejectsUnsupportedLabelsAndProbabilities(){
        // Both labels are present in the input, but the model may not swap their point associations.
        String c=create(student,scope(own));provider.bad="RECORD_NEEDS 的平台状态是学习中。";String r=complete(student,c);
        assertThat(savedError(r)).isEqualTo("OUTPUT_REJECTED");assertThat(assistantCount(r)).isZero();
        provider.bad="掌握概率为百分之八十。";String second=complete(student,c);
        assertThat(savedError(second)).isEqualTo("OUTPUT_REJECTED");assertThat(assistantCount(second)).isZero();
        provider.bad=null;String third=complete(student,c);
        assertThat(ai.request(student,third)).containsEntry("status","completed");
    }
    @Test void allSixHttpContractsAndScopeObjectOverride()throws Exception{
        String password="TestOnlyAa123!";jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),student.id());
        var grant=auth.login(student.username(),password,null,"records-http");var cookie=new Cookie("lp_session",grant.token());
        String token=csrf.sessionToken(grant.id(),grant.csrfSecret()),base="/api/v1/ai";
        mvc.perform(get(base+"/capabilities").param("scopeType","studentRecords").param("objectId",foreign).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get(base+"/capabilities").param("scopeType","studentRecordsSummary").param("objectId",own).cookie(cookie)).andExpect(status().isUnprocessableEntity());
        var cap=mvc.perform(get(base+"/capabilities").param("scopeType","studentRecords").param("objectId",own).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_getAiCapabilities",cap.getResponse().getContentAsString());
        var created=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content(json.writeValueAsString(map("scopeRef",map("scopeType","studentRecords","objectId",own)))))
                .andExpect(status().isCreated()).andReturn();TutoringSchemaAssertions.response("Response_createAiConversation",created.getResponse().getContentAsString());
        String c=json.readTree(created.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
        var list=mvc.perform(get(base+"/conversations").param("scopeType","studentRecords").param("objectId",own).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_listAiConversations",list.getResponse().getContentAsString());
        mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"review\",\"message\":\"错误\"}")).andExpect(status().isUnprocessableEntity());
        var accepted=mvc.perform(post(base+"/conversations/"+c+"/messages").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content("{\"action\":\"interpret\",\"message\":\"解释\"}"))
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
        public Output generate(Context ctx){last=ctx;calls++;if(onCall!=null){var r=onCall;onCall=null;r.run();}
            return new Output(ctx.allowedModes().getFirst(),ctx.hintLevel(),bad==null?"先复习一个知识点，再完成一道自查练习。":bad,"review_concept",20,10);}
    }
}
