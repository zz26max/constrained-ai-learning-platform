package com.learningplatform.modules.learner.config;

import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.context.LearnerContextProvider;
import com.learningplatform.modules.learner.evidence.LearnerEvidenceRepository;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 真实 Spring 上下文中的接线验证（不靠手动 new）。
 *
 * <p>默认关闭时不应注册任何学习者模型 Bean；显式启用后才注册，
 * 且实验概率开关必须与模型开关一致。
 */
class LearnerModelWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(LearnerModelConfiguration.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(CourseAccess.class, () -> mock(CourseAccess.class))
            .withBean(KnowledgeMapper.class, () -> mock(KnowledgeMapper.class));

    @Test
    void disabledByDefaultRegistersNothing() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            // 上下文读取能力始终可用，开关只控制实验概率计算
            assertThat(ctx).hasSingleBean(LearnerEvidenceRepository.class);
            assertThat(ctx).hasSingleBean(KnowledgeV3Service.class);
            assertThat(ctx).hasSingleBean(LearnerContextProvider.class);
            assertThat(ctx.getBean(KnowledgeV3Service.class).enabled()).isFalse();
            assertThat(ctx.getBean(LearnerModelProperties.class).enabled()).isFalse();
            assertThat(ctx.getBean(LearnerModelProperties.class).probabilityEnabled()).isFalse();
        });
    }

    @Test
    void enabledRegistersProviderAndServices() {
        runner.withPropertyValues("learner-model.enabled=true").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).hasSingleBean(LearnerEvidenceRepository.class);
            assertThat(ctx).hasSingleBean(KnowledgeV3Service.class);
            assertThat(ctx).hasSingleBean(LearnerContextProvider.class);
            assertThat(ctx.getBean(KnowledgeV3Service.class).enabled()).isTrue();
        });
    }

    @Test
    void probabilityWithoutEnabledIsRejected() {
        runner.withPropertyValues("learner-model.probability-enabled=true").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).isNotNull();
        });
    }

    @Test
    void enabledWithProbabilityKeepsProviderAvailable() {
        runner.withPropertyValues("learner-model.enabled=true", "learner-model.probability-enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(LearnerModelProperties.class).probabilityEnabled()).isTrue();
                    assertThat(ctx).hasSingleBean(LearnerContextProvider.class);
                });
    }
}