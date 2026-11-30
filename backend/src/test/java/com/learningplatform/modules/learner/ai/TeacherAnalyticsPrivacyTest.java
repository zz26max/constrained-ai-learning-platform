package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.analytics.dto.OfferingAnalyticsDTOs.KnowledgeStateDistributionDTO;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class TeacherAnalyticsPrivacyTest {
    @Test void wholePartitionIsSuppressedIfAnyPositiveCellOrComplementIsSmall(){
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(4,0,0,0),4)).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(6,4,0,0),10)).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(5,5,2,0),12)).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(12,0,0,0),12)).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(5,5,0,0),11)).isEmpty();
    }
    @Test void onlyCoarseSafeGroupsNotTotalsOrRatesAreReleased(){
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(5,5,0,0),10))
                .containsExactly("基本掌握：5–9人","需要练习：5–9人");
        assertThat(TeacherAnalyticsPrivacy.distribution(new KnowledgeStateDistributionDTO(12,6,0,7),25))
                .containsExactly("基本掌握：10–19人","需要练习：5–9人","证据不足：5–9人");
    }
    @Test void confirmedIssueRequiresBothGroupsAndControlledVocabulary(){
        assertThat(TeacherAnalyticsPrivacy.issue("box_model",5,10)).isEqualTo("盒模型");
        assertThat(TeacherAnalyticsPrivacy.issue("box_model",4,12)).isNull();
        assertThat(TeacherAnalyticsPrivacy.issue("box_model",5,9)).isNull();
        assertThat(TeacherAnalyticsPrivacy.issue("private_custom_tag",5,10)).isNull();
    }
    @Test void onlyExactControlledCurriculumTopicsCanBeSent(){
        assertThat(TeacherAnalyticsPrivacy.controlledTopic("盒模型")).isEqualTo("盒模型");
        assertThat(TeacherAnalyticsPrivacy.controlledTopic("张三同学的盒模型复习")).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.controlledTopic("盒模型 张三")).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.controlledTopic("任意知识点标题")).isEmpty();
        assertThat(TeacherAnalyticsPrivacy.pointAlias(0)).isEqualTo("知识点甲");
    }
}
