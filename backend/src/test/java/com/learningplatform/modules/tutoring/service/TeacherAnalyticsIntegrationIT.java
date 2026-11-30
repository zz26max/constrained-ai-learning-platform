package com.learningplatform.modules.tutoring.service;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.analytics.service.OfferingAnalyticsService;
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
import java.util.ArrayList;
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
        "AI_WORKER_ENABLED=false","AI_TEACHER_ANALYTICS_ENABLED=true","AI_TEACHER_ANALYTICS_DATA_APPROVED=true",
        "AI_STUDENT_RECORDS_ENABLED=true","AI_STUDENT_RECORDS_DATA_APPROVED=true"})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@Testcontainers @Import(TeacherAnalyticsIntegrationIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class TeacherAnalyticsIntegrationIT {
    static final Instant NOW=Instant.parse("2026-10-24T08:00:00Z");
    @Container static final MySQLContainer mysql=new MySQLContainer("mysql:8.4.11")
            .withDatabaseName("teacher_ai_it").withUsername("teacherqa").withPassword(UUID.randomUUID().toString())
            .withCommand("--default-time-zone=+00:00","--transaction-isolation=READ-COMMITTED");
    @DynamicPropertySource static void data(DynamicPropertyRegistry r){
        r.add("spring.datasource.url",mysql::getJdbcUrl);r.add("spring.datasource.username",mysql::getUsername);r.add("spring.datasource.password",mysql::getPassword);
    }
    @Autowired JdbcTemplate jdbc;@Autowired CourseService courses;@Autowired AssignmentService assignments;
    @Autowired OfferingAnalyticsService analytics;
    @Autowired AiFacade ai;@Autowired GeneralAiWorker worker;@MockitoSpyBean AiGeneralStore store;
    @Autowired FakeProvider provider;@Autowired MockMvc mvc;@Autowired DatabaseSessionService auth;
    @Autowired CsrfTokenService csrf;@Autowired PasswordEncoder passwords;
    final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
    UserDTO teacher,otherTeacher;List<UserDTO> students;
    String term,course,own,foreign,safePoint,smallPoint;
    record Evaluation(String assignment,String submission,String feedback){}
    List<Evaluation> safeEvaluations;

    @BeforeEach void seed(){
        provider.calls=0;provider.last=null;provider.bad=null;provider.onCall=null;
        teacher=user("teacher");otherTeacher=user("teacher");insert(teacher);insert(otherTeacher);
        students=new ArrayList<>();safeEvaluations=new ArrayList<>();
        term=id();course=id();
        jdbc.update("INSERT INTO terms(id,label,starts_at,ends_at,is_current,created_at,updated_at) VALUES(?,?,?,?,0,?,?)",
                term,"教学分析合成学期",ts(NOW.minusSeconds(10000)),ts(NOW.plusSeconds(900000)),ts(NOW),ts(NOW));
        jdbc.update("INSERT INTO courses(id,code,mark,title,description,status,created_by,created_at,updated_at) VALUES(?,?,?,?,?,'active',?,?,?)",
                course,id(),"QA","PRIVATE_COURSE","PRIVATE_COURSE_DESC",teacher.id(),ts(NOW),ts(NOW));
        own=offering(teacher,"PRIVATE_OWN");foreign=offering(otherTeacher,"PRIVATE_FOREIGN");
        addStudents(4);
        safePoint=point(teacher,own,"张三同学的盒模型复习",1);
        smallPoint=point(teacher,own,"TEACH_SMALL_POINT",2);
        point(otherTeacher,foreign,"FOREIGN_POINT",1);
    }
    private void insert(UserDTO u){jdbc.update(
            "INSERT INTO users(id,username,display_name,password_hash,roles,status,created_at,updated_at) VALUES(?,?,?,'TEST_ONLY',CAST(? AS JSON),'active',?,?)",
            u.id(),u.username(),u.displayName(),json.writeValueAsString(u.roles()),ts(NOW),ts(NOW));}
    private String offering(UserDTO who,String title){
        return courses.createOffering(who,Map.of("courseId",course,"termId",term,
                "title",title,"groupName",title,"progressUnit","chapter"),"it").id();
    }
    private void addStudents(int count){
        var invite=courses.createInvite(teacher,own,Map.of("expiresAt",NOW.plusSeconds(5000).toString(),"maxUses",count),"it");
        for(int i=0;i<count;i++){
            var u=user("student");insert(u);courses.enroll(u,Map.of("inviteCode",invite.inviteCode()),"it");students.add(u);
        }
    }
    private String point(UserDTO who,String offering,String title,int order){
        return courses.createKnowledgePoint(who,offering,map("chapterId",null,"title",title,"description","PRIVATE_POINT_DESCRIPTION","order",order),"it").id();
    }
    private String task(String point){
        String a=assignments.createAssignment(teacher,own,map("chapterId",null,"title","PRIVATE_ASSIGNMENT_TITLE","description","PRIVATE_TASK_DESCRIPTION",
                "estimatedMinutes",30,"type","text","isRequired",true,"dueAt",NOW.plusSeconds(7200).toString(),"lateUntil",null,
                "allowResubmit",true,"maxAttempts",3,"maxScore",100,"requirements",List.of("PRIVATE_REQUIREMENT"),
                "rubric",List.of(map("criterionId","analysis","title","PRIVATE_RUBRIC","description","PRIVATE_RUBRIC_DESC","maxScore",100)),
                "initialFiles",List.of(map("path","answer.md","content","")),"knowledgePointIds",List.of(point)),"it").id();
        assignments.publishAssignment(teacher,a,"it");return a;
    }
    private Evaluation evaluation(UserDTO student,String a,String point,String tag,boolean published){
        assignments.saveWorkspace(student,a,Map.of("baseRevision",0,"files",List.of(Map.of("path","answer.md","content","PRIVATE_WORKSPACE_BODY")),
                "activeFile","answer.md"),"it");
        String s=assignments.submitAssignment(student,a,Map.of("workspaceRevision",1,"reflection","PRIVATE_REFLECTION"),"it").submission().id();
        var f=assignments.saveFeedback(teacher,s,map("baseVersion",0,"score",91,"comment","PRIVATE_FEEDBACK",
                "rubricResults",List.of(map("criterionId","analysis","score",91,"comment","PRIVATE_RUBRIC_COMMENT")),
                "knowledgeEvaluations",List.of(map("knowledgePointId",point,"result","needs_practice","note","PRIVATE_EVIDENCE_NOTE")),
                "issueTags",List.of(tag)),"it").feedback().id();
        if(published)assignments.publishFeedback(teacher,s,Map.of("baseVersion",1),"it");
        return new Evaluation(a,s,f);
    }
    private void large(){
        addStudents(6);
        String a=task(safePoint);
        for(int i=0;i<5;i++)safeEvaluations.add(evaluation(students.get(i),a,safePoint,"box_model",true));
        evaluation(students.getFirst(),task(smallPoint),smallPoint,"layout_overflow",true);
    }
    private AiScopeRef scope(String offering){return new AiScopeRef("teacherOfferingAnalytics",offering,null);}
    private String create(UserDTO owner,AiScopeRef ref){return (String)ai.create(owner,Map.of("scopeRef",map("scopeType",ref.scopeType(),"objectId",ref.objectId()))).get("conversationRef");}
    private String send(UserDTO owner,String c,String action,String text){return (String)ai.send(owner,c,Map.of("action",action,"message",text)).get("requestRef");}
    private String complete(String c){String r=send(teacher,c,"interpret","解释");worker.execute(raw(r));return r;}
    private String raw(String ref){assertThat(ref).startsWith("general:");return ref.substring(8);}
    private String material(){return String.join("\n",provider.last.publicMaterials());}
    private int assistantCount(String r){return jdbc.queryForObject("SELECT COUNT(*) FROM ai_messages WHERE request_id=? AND role='assistant'",Integer.class,raw(r));}
    private String savedError(String r){return jdbc.queryForObject("SELECT error_code FROM ai_requests WHERE id=?",String.class,raw(r));}
    private void error(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(code));}
    private void revoke(UserDTO who){jdbc.update("UPDATE offering_members SET status='inactive' WHERE offering_id=? AND user_id=?",own,who.id());}

    @Test void smallClassAndSmallComplementSendNoStatisticsOrFreeText(){
        String c=create(teacher,scope(own)),r=send(teacher,c,"ask","PRIVATE_TEACHER_TEXT 李同学 95分 共性困难");
        worker.execute(raw(r));assertThat(ai.request(teacher,r)).containsEntry("status","completed");
        assertThat(provider.last.publicMaterials()).containsExactly("本次没有满足外发条件的班级聚合摘要，请仅提供通用教学指导。");
        assertThat(provider.last.question()).isEqualTo("请依据已审核的共性方向建议课堂检查。");
        assertThat(provider.last.history()).isEmpty();assertThat(provider.last.workspace()).isNull();
        addStudents(3);
        error(()->ai.messages(teacher,c,1,20),"NOT_FOUND");
        complete(create(teacher,scope(own)));
        assertThat(material()).doesNotContain("张三","知识点甲","TEACH_SMALL_POINT","PRIVATE_","7人");
    }
    @Test void aggregatesReuseOfficialStatesAndSuppressWholeUnsafeRowsAndIssueComplements(){
        large();
        // Duplicated confirmed tags from one student must not inflate the common-issue count.
        evaluation(students.getFirst(),task(smallPoint),smallPoint,"layout_overflow",true);
        var official=analytics.mastery(own,teacher);
        var safe=official.items().stream().filter(p->p.knowledgePointId().equals(safePoint)).findFirst().orElseThrow();
        assertThat(safe.distribution().needsPractice()).isEqualTo(5);
        assertThat(safe.distribution().insufficientEvidence()).isEqualTo(5);
        var small=official.items().stream().filter(p->p.knowledgePointId().equals(smallPoint)).findFirst().orElseThrow();
        assertThat(small.distribution().needsPractice()).isEqualTo(1);
        long evidence=jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_evidence WHERE offering_id=?",Long.class,own);
        String r=complete(create(teacher,scope(own)));
        assertThat(ai.request(teacher,r)).containsEntry("status","completed");
        assertThat(provider.last.publicMaterials()).containsExactly(
                "知识点甲；安全状态分布：需要练习：5–9人，证据不足：5–9人","已确认共性复习方向：盒模型");
        assertThat(material()).doesNotContain("张三","张三同学的盒模型复习","知识点乙","TEACH_SMALL_POINT","FOREIGN_POINT","布局溢出","PRIVATE_","10人","91",own,safePoint,safeEvaluations.getFirst().feedback(),students.getFirst().id());
        assertThat(provider.last.learnerGuidance()).isNull();assertThat(provider.last.history()).isEmpty();
        assertThat((String)((Map<?,?>)ai.request(teacher,r).get("result")).get("content"))
                .contains("平台已审核班级摘要（非 AI 判断）","知识点甲（张三同学的盒模型复习）","AI 教学建议：","5–9人");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_evidence WHERE offering_id=?",Long.class,own)).isEqualTo(evidence);
    }
    @Test void authorityAndScopeIsolation(){
        assertThat(ai.capabilities(teacher,scope(own))).containsEntry("enabled",true)
                .containsEntry("allowedActions",List.of("ask","interpret","suggest"));
        error(()->ai.capabilities(teacher,scope(foreign)),"NOT_FOUND");
        error(()->ai.capabilities(students.getFirst(),scope(own)),"FORBIDDEN");
        String c=create(teacher,scope(own)),r=complete(c);
        error(()->ai.messages(otherTeacher,c,1,20),"NOT_FOUND");error(()->ai.request(otherTeacher,r),"NOT_FOUND");
        revoke(teacher);error(()->ai.request(teacher,r),"NOT_FOUND");
    }
    @Test void cohortChangeHidesOldHistoryAndNewSmallContextIsSuppressed(){
        large();String c=create(teacher,scope(own)),r=complete(c);
        assertThat(material()).contains("知识点甲");
        revoke(students.getLast());
        error(()->ai.request(teacher,r),"NOT_FOUND");error(()->ai.messages(teacher,c,1,20),"NOT_FOUND");
        error(()->send(teacher,c,"suggest","继续"),"NOT_FOUND");
        String next=complete(create(teacher,scope(own)));
        assertThat(ai.request(teacher,next)).containsEntry("status","completed");
        assertThat(material()).doesNotContain("知识点甲","盒模型");
    }
    @Test void publicationChangingSafePartitionDuringProviderPreventsDelivery(){
        large();
        var draft=evaluation(students.get(5),safeEvaluations.getFirst().assignment(),safePoint,"box_model",false);
        String c=create(teacher,scope(own)),r=send(teacher,c,"interpret","解释");
        provider.onCall=()->assignments.publishFeedback(teacher,draft.submission(),Map.of("baseVersion",1),"it");
        worker.execute(raw(r));assertThat(savedError(r)).isEqualTo("POLICY_REJECTED");assertThat(assistantCount(r)).isZero();
        String next=complete(c);assertThat(ai.request(teacher,next)).containsEntry("status","completed");
        assertThat(material()).doesNotContain("知识点甲","盒模型");
    }
    @Test void finalDeliverySerializesWithTeacherPublication()throws Exception{
        large();var draft=evaluation(students.get(5),safeEvaluations.getFirst().assignment(),safePoint,"box_model",false);
        String c=create(teacher,scope(own)),r=send(teacher,c,"suggest","教学建议");
        var inside=new CountDownLatch(1);var release=new CountDownLatch(1);var started=new CountDownLatch(1);
        doAnswer(invocation->{inside.countDown();
            if(!release.await(20,TimeUnit.SECONDS))throw new IllegalStateException("test delivery release timeout");
            return invocation.callRealMethod();
        }).when(store).deliverReviewed(eq(raw(r)),anyString(),anyString(),anyString());
        try(var pool=Executors.newFixedThreadPool(2)){
            var delivery=pool.submit(()->worker.execute(raw(r)));
            try{
                assertThat(inside.await(15,TimeUnit.SECONDS)).isTrue();
                var publish=pool.submit(()->{started.countDown();return assignments.publishFeedback(teacher,draft.submission(),Map.of("baseVersion",1),"it");});
                assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(()->publish.get(500,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                release.countDown();delivery.get(20,TimeUnit.SECONDS);publish.get(20,TimeUnit.SECONDS);
            }finally{release.countDown();}
        }
        assertThat(ai.request(teacher,r)).containsEntry("status","completed");
        complete(c);assertThat(material()).doesNotContain("知识点甲");
    }
    @Test void archivedOfferingOnlyReadsAuthorizedRetainedHistory(){
        String c=create(teacher,scope(own)),r=complete(c);courses.archiveOffering(teacher,own,"it");
        assertThat(ai.capabilities(teacher,scope(own))).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThat(ai.request(teacher,r)).containsEntry("status","completed");
        error(()->send(teacher,c,"suggest","归档后"),"OFFERING_ARCHIVED");
        assertThat(provider.calls).isEqualTo(1);
    }
    @Test void sharedPendingAndBudgetAndOutputClaimGuard(){
        String c=create(teacher,scope(own)),duplicate=create(teacher,scope(own));
        String r=send(teacher,c,"ask","解释");error(()->send(teacher,duplicate,"suggest","重复"),"AI_REQUEST_IN_PROGRESS");
        provider.bad="全班有一个学生需要练习。";worker.execute(raw(r));
        assertThat(savedError(r)).isEqualTo("OUTPUT_REJECTED");assertThat(assistantCount(r)).isZero();
        provider.bad="掌握率 95%";String next=complete(c);assertThat(savedError(next)).isEqualTo("OUTPUT_REJECTED");
        provider.bad=null;String third=complete(c);assertThat(ai.request(teacher,third)).containsEntry("status","completed");
        error(()->send(teacher,c,"suggest","第四问"),"RATE_LIMITED");
    }
    @Test void allSixHttpContractsAndScopeObjectOverride()throws Exception{
        String password="TestOnlyAa123!";jdbc.update("UPDATE users SET password_hash=? WHERE id=?",passwords.encode(password),teacher.id());
        var grant=auth.login(teacher.username(),password,null,"teacher-ai-http");var cookie=new Cookie("lp_session",grant.token());
        String token=csrf.sessionToken(grant.id(),grant.csrfSecret()),base="/api/v1/ai";
        mvc.perform(get(base+"/capabilities").param("scopeType","teacherOfferingAnalytics").param("objectId",foreign).cookie(cookie)).andExpect(status().isNotFound());
        mvc.perform(get(base+"/capabilities").param("scopeType","teacherOfferingAnalytics").param("objectId",own).param("offeringId",own).cookie(cookie)).andExpect(status().isUnprocessableEntity());
        var cap=mvc.perform(get(base+"/capabilities").param("scopeType","teacherOfferingAnalytics").param("objectId",own).cookie(cookie))
                .andExpect(status().isOk()).andReturn();TutoringSchemaAssertions.response("Response_getAiCapabilities",cap.getResponse().getContentAsString());
        var created=mvc.perform(post(base+"/conversations").cookie(cookie).header("Origin","http://127.0.0.1:4173")
                .header("X-CSRF-Token",token).contentType("application/json").content(json.writeValueAsString(map("scopeRef",map("scopeType","teacherOfferingAnalytics","objectId",own)))))
                .andExpect(status().isCreated()).andReturn();TutoringSchemaAssertions.response("Response_createAiConversation",created.getResponse().getContentAsString());
        String c=json.readTree(created.getResponse().getContentAsString()).path("data").path("conversationRef").asText();
        var list=mvc.perform(get(base+"/conversations").param("scopeType","teacherOfferingAnalytics").param("objectId",own).cookie(cookie))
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
            return new Output(ctx.allowedModes().getFirst(),ctx.hintLevel(),bad==null?"建议组织概念对比，再安排课堂自查与反馈。":bad,"review_concept",20,10);}
    }
}
