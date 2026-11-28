package com.learningplatform.modules.learner.context;

import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.config.LearnerModelProperties;
import com.learningplatform.modules.learner.evidence.LearnerEvidenceRepository;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LearnerRuleContextTest {
    private final LearnerEvidenceRepository repository = mock(LearnerEvidenceRepository.class);
    private final KnowledgeV3Service v3 = mock(KnowledgeV3Service.class);
    private final CourseAccess access = mock(CourseAccess.class);
    private final KnowledgeMapper knowledge = mock(KnowledgeMapper.class);
    private final UserDTO student = new UserDTO("student", null, null, List.of("student"));

    @Test void ruleOnlyReadsNeverTouchExperimentalEvidenceEvenWhenModelEnabled() {
        var provider = new JdbcLearnerContextProvider(repository, v3,
                new LearnerModelProperties(true, true), access, knowledge);
        when(repository.knowledgePointInOffering("point", "offering")).thenReturn(true);
        when(knowledge.recent("student", "offering", "point")).thenReturn(List.of(
                new KnowledgeMapper.Evidence("ev","submission","feedback","assignment","title",
                        "needs_practice","private note", Instant.EPOCH)));
        assertThat(provider.forRuleKnowledgePoints(student, "offering", "student", List.of("point")))
                .containsExactly(new LearnerRuleContext("point", "needs_practice"));
        verify(access).requireStudent(student, "offering", false);
        verify(repository).knowledgePointInOffering("point", "offering");
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(v3);
    }

    @Test void ruleOnlyPathStillRequiresOwnerAndCourseKnowledgeScope() {
        var provider = new JdbcLearnerContextProvider(repository, v3,
                LearnerModelProperties.DEFAULT, access, knowledge);
        assertThatThrownBy(() -> provider.forRuleKnowledgePoints(student, "offering", "other", List.of("point")))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(access, repository, knowledge, v3);
        when(repository.knowledgePointInOffering("point", "offering")).thenReturn(false);
        assertThatThrownBy(() -> provider.forRuleKnowledgePoints(student, "offering", "student", List.of("point")))
                .isInstanceOf(SecurityException.class);
        verifyNoInteractions(knowledge, v3);
    }
}
