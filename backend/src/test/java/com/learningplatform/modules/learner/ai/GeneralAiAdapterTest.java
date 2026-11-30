package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GeneralAiAdapterTest {
    private final String offering="00000000-0000-4000-8000-000000000123";
    private final AiScopeRef ref=new AiScopeRef("courseOffering",offering,null);
    private final UserDTO user=new UserDTO("00000000-0000-4000-8000-000000000456","student","测试",List.of("student"));

    @Test void closedSceneDoesNotResolveOrReadBusinessObjects(){
        var scene=mock(GeneralAiScene.class);when(scene.scenario()).thenReturn(AiScenario.COURSE_LEARNING);
        var provider=mock(TutoringProvider.class);var store=mock(AiGeneralStore.class);
        var adapter=adapter(scene,store,provider);
        assertThat(adapter.capabilities(user,ref)).containsEntry("enabled",false).containsEntry("historyAvailable",false);
        verify(scene,never()).resolve(any(),any(),anyBoolean());verifyNoInteractions(provider,store);
        assertThatThrownBy(()->adapter.create(user,ref)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo("AI_DISABLED"));
        verify(scene,never()).resolve(any(),any(),anyBoolean());
    }
    @Test void courseApprovalIndependentOfSceneAndProvider(){
        var scene=mock(GeneralAiScene.class);when(scene.scenario()).thenReturn(AiScenario.COURSE_LEARNING);
        when(scene.opened()).thenReturn(true);when(scene.resolve(eq(user),eq(ref),anyBoolean())).thenReturn(
                new GeneralAiScene.Resolved(new AiGeneralStore.Scope(AiScenario.COURSE_LEARNING,"courseOffering",offering,null,null,null),true));
        when(scene.boundary()).thenReturn("课程");
        var provider=mock(TutoringProvider.class);when(provider.available()).thenReturn(true);
        var store=mock(AiGeneralStore.class);var adapter=adapter(scene,store,provider);
        assertThat(adapter.capabilities(user,ref)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThatThrownBy(()->adapter.create(user,ref)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo("AI_DISABLED"));
        verifyNoInteractions(store);verify(provider,never()).available();
        when(scene.dataApproved()).thenReturn(true);
        when(scene.actions()).thenReturn(List.of("ask","explain"));
        assertThat(adapter.capabilities(user,ref)).containsEntry("enabled",true);
        when(provider.available()).thenReturn(false);
        assertThat(adapter.capabilities(user,ref)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
    }
    @Test void studentHomeOpeningAndApprovalDoNotReadTaskContext(){
        var query=mock(StudentHomeContextQuery.class);var store=mock(AiGeneralStore.class);
        var provider=mock(TutoringProvider.class);when(provider.available()).thenReturn(true);
        var home=new AiScopeRef("studentHome",null,null);
        var disabled=adapter(new StudentHomeLearningScene(query,false,true),store,provider);
        assertThat(disabled.capabilities(user,home)).containsEntry("enabled",false).containsEntry("historyAvailable",false);
        var unapproved=adapter(new StudentHomeLearningScene(query,true,false),store,provider);
        assertThat(unapproved.capabilities(user,home)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThatThrownBy(()->unapproved.create(user,home)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo("AI_DISABLED"));
        verifyNoInteractions(query,store);verify(provider,never()).available();
    }
    @Test void publishedReviewClosedDoesNotQueryFeedbackAndApprovalIsIndependent(){
        var query=mock(PublishedReviewContextQuery.class);var access=mock(com.learningplatform.modules.courses.service.CourseAccess.class);
        var store=mock(AiGeneralStore.class);var provider=mock(TutoringProvider.class);when(provider.available()).thenReturn(true);
        var review=new AiScopeRef("publishedReview",offering,null);
        var disabled=adapter(new PublishedReviewScene(query,access,mock(JdbcTemplate.class),false,true),store,provider);
        assertThat(disabled.capabilities(user,review)).containsEntry("enabled",false).containsEntry("historyAvailable",false);
        verifyNoInteractions(query,access,store,provider);
        var scene=mock(GeneralAiScene.class);when(scene.scenario()).thenReturn(AiScenario.ASSIGNMENT_REVIEW);
        when(scene.opened()).thenReturn(true);when(scene.resolve(eq(user),eq(review),anyBoolean())).thenReturn(
                new GeneralAiScene.Resolved(new AiGeneralStore.Scope(AiScenario.ASSIGNMENT_REVIEW,"publishedReview",offering,null,null,offering),true));
        var unapproved=adapter(scene,store,provider);
        assertThat(unapproved.capabilities(user,review)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThatThrownBy(()->unapproved.create(user,review)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo("AI_DISABLED"));
        verify(scene,never()).prepare(anyString(),any(),anyString(),anyString(),anyList(),anyBoolean());
        verifyNoInteractions(store,provider);
    }
    @Test void studentRecordsDisabledOrUnapprovedDoesNotReadKnowledgeContext(){
        var query=mock(StudentRecordsContextQuery.class);var access=mock(com.learningplatform.modules.courses.service.CourseAccess.class);
        var store=mock(AiGeneralStore.class);var provider=mock(TutoringProvider.class);when(provider.available()).thenReturn(true);
        var summary=new AiScopeRef("studentRecordsSummary",null,null);
        var disabled=adapter(new StudentRecordsScene(query,access,mock(JdbcTemplate.class),false,true),store,provider);
        assertThat(disabled.capabilities(user,summary)).containsEntry("enabled",false).containsEntry("historyAvailable",false);
        var unapproved=adapter(new StudentRecordsScene(query,access,mock(JdbcTemplate.class),true,false),store,provider);
        assertThat(unapproved.capabilities(user,summary)).containsEntry("enabled",false).containsEntry("historyAvailable",true);
        assertThatThrownBy(()->unapproved.create(user,summary)).isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo("AI_DISABLED"));
        verifyNoInteractions(query,access,store,provider);
    }
    @Test void teacherAnalyticsDisabledDoesNotReadAnyClass(){
        var query=mock(TeacherAnalyticsContextQuery.class);var access=mock(com.learningplatform.modules.courses.service.CourseAccess.class);
        var provider=mock(TutoringProvider.class);var store=mock(AiGeneralStore.class);
        var teacher=new UserDTO(user.id(),user.username(),user.displayName(),List.of("teacher"));
        var disabled=adapter(new TeacherAnalyticsScene(query,access,mock(JdbcTemplate.class),false,true),store,provider);
        assertThat(disabled.capabilities(teacher,new AiScopeRef("teacherOfferingAnalytics",offering,null)))
                .containsEntry("enabled",false).containsEntry("historyAvailable",false);
        verifyNoInteractions(query,access,store,provider);
    }
    private GeneralAiAdapter adapter(GeneralAiScene scene,AiGeneralStore store,TutoringProvider provider){
        return new GeneralAiAdapter(List.of(scene),store,mock(AiAdmission.class),mock(UserMapper.class),
                mock(JdbcTemplate.class),provider,JsonMapper.builder().build());
    }
}
