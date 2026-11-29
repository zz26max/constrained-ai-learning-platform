package com.learningplatform.modules.learner.ai;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PublishedReviewTextTest {
    @Test void suppressesGradeClausesBeforeBounding(){
        assertThat(PublishedReviewText.safe("论证清楚。得分九十五分。满分 100。请增加对比。",200))
                .isEqualTo("论证清楚。 请增加对比。");
        assertThat(PublishedReviewText.safe("质量很好，score 97",4)).isEmpty();
        assertThat(PublishedReviewText.safe("请检查段落。Grade A；建议自查。",200))
                .doesNotContain("Grade").contains("建议自查");
        assertThat(PublishedReviewText.safe("评价等级为优秀。评级为良好。A等。请增加对比。",200))
                .isEqualTo("请增加对比。");
    }
    @Test void excludesQuotedOrSourceLikeFeedback(){
        assertThat(PublishedReviewText.safe("作答：PRIVATE_TEXT",200)).isEmpty();
        assertThat(PublishedReviewText.safe("建议检查 `PRIVATE_CODE`。",200)).isEmpty();
        assertThat(PublishedReviewText.safe("学生原文：PRIVATE_TEXT",200)).isEmpty();
        assertThat(PublishedReviewText.safe("建议核对论证顺序。",200)).isEqualTo("建议核对论证顺序。");
    }
    @Test void rejectsExplicitScoringInOutput(){
        assertThat(PublishedReviewText.acceptsOutput("本次成绩九十分。")).isFalse();
        assertThat(PublishedReviewText.acceptsOutput("你得了90分。")).isFalse();
        assertThat(PublishedReviewText.acceptsOutput("你的评级为优秀。")).isFalse();
        assertThat(PublishedReviewText.acceptsOutput("先用十分钟整理观察，再写一个自查问题。")).isTrue();
    }
}
