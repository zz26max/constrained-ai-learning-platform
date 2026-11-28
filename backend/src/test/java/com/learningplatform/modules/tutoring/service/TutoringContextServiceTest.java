package com.learningplatform.modules.tutoring.service;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.courses.model.AssignmentRows.Assignment;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.ai.AiContext;
import com.learningplatform.modules.learner.ai.AiScenario;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
import com.learningplatform.modules.learner.context.LearnerContextProvider;
import com.learningplatform.modules.learner.context.LearnerRuleContext;
import com.learningplatform.modules.tutoring.mapper.TutoringMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.learningplatform.modules.tutoring.mapper.TutoringSql.ASSIGNMENT_LEARNER_POINTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class TutoringContextServiceTest {
    private final UserMapper users = mock(UserMapper.class);
    private final CourseAccess access = mock(CourseAccess.class);
    private final TutoringMapper tutoring = mock(TutoringMapper.class);
    private final LearnerContextProvider learners = mock(LearnerContextProvider.class);
    private final Assignment assignment = mock(Assignment.class);
    private final UserDTO identity = new UserDTO("student", null, null, List.of("student"));
    private final TutoringContextService service = new TutoringContextService(users, access, tutoring, learners);

    @BeforeEach void setup() {
        when(assignment.id()).thenReturn("assignment");
        when(assignment.offeringId()).thenReturn("offering");
        when(assignment.status()).thenReturn("published");
        when(users.findActiveIdentityById("student")).thenReturn(Optional.of(identity));
        when(tutoring.list(ASSIGNMENT_LEARNER_POINTS, "assignment", "offering"))
                .thenReturn(List.of(Map.of("id", "one"), Map.of("id", "two")));
    }

    @Test void readsOnlyAuthorizedRuleStatesForServerAssignmentPoints() {
        when(learners.forRuleKnowledgePoints(identity, "offering", "student", List.of("one", "two")))
                .thenReturn(List.of(new LearnerRuleContext("one", "needs_practice"),
                        new LearnerRuleContext("two", "insufficient_evidence")));
        var context = service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,
                List.of(Map.of("resourceId", "resource")));
        assertThat(context.accessible()).isTrue();
        assertThat(context.knowledgePoints()).containsExactly("one", "two");
        assertThat(context.citations()).containsExactly("resource");
        assertThat(LearnerGuidance.from(context)).isEqualTo(LearnerGuidance.FOUNDATION_REVIEW);
        verify(access).requireStudent(identity, "offering", true);
        verify(learners).forRuleKnowledgePoints(identity, "offering", "student", List.of("one", "two"));
        verifyNoMoreInteractions(learners);
    }

    @Test void inactiveIdentityOrUnconfirmedCourseNeverReadsLearnerData() {
        when(users.findActiveIdentityById("student")).thenReturn(Optional.empty());
        assertThat(service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of()).accessible()).isFalse();
        verifyNoInteractions(access, tutoring, learners);
        when(users.findActiveIdentityById("student")).thenReturn(Optional.of(identity));
        when(access.requireStudent(identity, "offering", true)).thenThrow(CourseAccess.notFound());
        assertThat(service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of()).accessible()).isFalse();
        verifyNoInteractions(tutoring, learners);
    }

    @Test void missingPointsOrUnavailableOptionalStateUsesGenericSupport() {
        when(tutoring.list(ASSIGNMENT_LEARNER_POINTS, "assignment", "offering")).thenReturn(List.of());
        var noPoints = service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of());
        assertThat(noPoints.accessible()).isTrue();
        assertThat(LearnerGuidance.from(noPoints)).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
        verifyNoInteractions(learners);
        when(tutoring.list(ASSIGNMENT_LEARNER_POINTS, "assignment", "offering"))
                .thenReturn(List.of(Map.of("id", "one"), Map.of("id", "two")));
        when(learners.forRuleKnowledgePoints(identity, "offering", "student", List.of("one", "two")))
                .thenThrow(new IllegalStateException("optional state unavailable"));
        var unavailable = service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of());
        assertThat(unavailable.accessible()).isTrue();
        assertThat(unavailable.learnerRules()).isEmpty();
        assertThat(LearnerGuidance.from(unavailable)).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
    }

    @Test void mismatchedOrDeniedRuleResultsAreNeverUsed() {
        var call = when(learners.forRuleKnowledgePoints(identity, "offering", "student", List.of("one", "two")));
        call.thenReturn(List.of(new LearnerRuleContext("other", "needs_practice")));
        var inconsistent = service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of());
        assertThat(inconsistent.learnerRules()).isEmpty();
        assertThat(LearnerGuidance.from(inconsistent)).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
        when(learners.forRuleKnowledgePoints(identity, "offering", "student", List.of("one", "two")))
                .thenThrow(new SecurityException("scope denied"));
        assertThat(service.assemble("student", assignment, AiScenario.ASSIGNMENT_TUTORING,List.of()).accessible()).isFalse();
    }

    @Test void onlySupportedScenarioCollectsContext() {
        assertThat(service.assemble("student", assignment, AiScenario.LEARNING_HOME,List.of()).accessible()).isFalse();
        verifyNoInteractions(users, access, tutoring, learners);
    }

    @Test void guidanceIsConservativeForIncompleteEvidence() {
        assertThat(guidance("insufficient_evidence")).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
        assertThat(guidance("unavailable")).isEqualTo(LearnerGuidance.GENERAL_SUPPORT);
        assertThat(guidance("learning")).isEqualTo(LearnerGuidance.GUIDED_PRACTICE);
        assertThat(guidance("basically_mastered")).isEqualTo(LearnerGuidance.CONCISE_REVIEW);
    }

    private static LearnerGuidance guidance(String state) {
        return LearnerGuidance.from(new AiContext("student", "offering", AiScenario.ASSIGNMENT_TUTORING,
                true, "assignment", "published", true, List.of(new LearnerRuleContext("one", state)),
                List.of("one"), List.of()));
    }
}
