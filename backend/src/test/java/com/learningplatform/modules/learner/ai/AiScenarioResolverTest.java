package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.model.AssignmentRows.Assignment;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 场景由服务端推导，客户端不参与决定。 */
class AiScenarioResolverTest {

    private final AiScenarioResolver resolver = new AiScenarioResolver();
    private final UserDTO student = new UserDTO("s1", "stu", "学生", List.of("student"));
    private final UserDTO teacher = new UserDTO("t1", "tea", "教师", List.of("teacher"));

    private Assignment assignment(String status) {
        Assignment a = mock(Assignment.class);
        when(a.status()).thenReturn(status);
        return a;
    }

    @Test
    void studentOwnsPublishedAssignmentYieldsTutoring() {
        assertThat(resolver.resolveForAssignment(student, assignment("published"), true))
                .isEqualTo(AiScenario.ASSIGNMENT_TUTORING);
    }

    @Test
    void studentWithoutOwnershipHasNoExecutableScenario() {
        assertThat(resolver.resolveForAssignment(student, assignment("published"), false))
                .isNull();
    }

    @Test
    void nonPublishedAssignmentDoesNotOpenAnotherScenario() {
        for (String status : List.of("draft", "archived")) {
            assertThat(resolver.resolveForAssignment(student, assignment(status), true)).isNull();
        }
    }

    @Test
    void teacherReviewNotYetEnabled() {
        assertThat(resolver.resolveForAssignment(teacher, assignment("published"), true))
                .isNull();
    }

    @Test
    void missingContextCannotAuthorizeAnotherScenario() {
        assertThat(resolver.resolveForAssignment(null, assignment("published"), true))
                .isNull();
        assertThat(resolver.resolveForAssignment(student, null, true))
                .isNull();
    }

    @Test
    void asynchronousScenarioUsesConfirmedStudentMembershipAndPublishedAssignment() {
        assertThat(resolver.resolveForStudentRequest(assignment("published"), true))
                .isEqualTo(AiScenario.ASSIGNMENT_TUTORING);
        assertThat(resolver.resolveForStudentRequest(assignment("published"), false)).isNull();
        assertThat(resolver.resolveForStudentRequest(assignment("archived"), true)).isNull();
        assertThat(resolver.resolveForStudentRequest(null, true)).isNull();
    }

    @Test
    void concreteStudentMembershipTakesPrecedenceOverOtherPlatformRoles() {
        var dual = new UserDTO("s2", "dual", "学生", List.of("teacher", "student"));
        assertThat(resolver.resolveForAssignment(dual, assignment("published"), true))
                .isEqualTo(AiScenario.ASSIGNMENT_TUTORING);
    }
}
