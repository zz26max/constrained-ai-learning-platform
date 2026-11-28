package com.learningplatform.modules.learner.config;

import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.context.JdbcLearnerContextProvider;
import com.learningplatform.modules.learner.context.LearnerContextProvider;
import com.learningplatform.modules.learner.evidence.LearnerEvidenceRepository;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 学习者模型接线。
 *
 * <p><b>上下文读取能力始终可用</b>：仓库、影子服务与 {@link LearnerContextProvider} 无条件注册。
 * {@code learner-model.enabled} 只控制 knowledge-v3 是否执行实验性概率计算；
 * 关闭时 Provider 仍完成课程授权并返回 knowledge-v2 规则状态。
 *
 * <p>授权复用 {@link CourseAccess}；规则状态复用 knowledge-v2
 * （{@link KnowledgeMapper#recent} + {@link KnowledgeMapper#inProgress} + KnowledgeService.state）。
 */
@Configuration
@EnableConfigurationProperties(LearnerModelProperties.class)
public class LearnerModelConfiguration {

    @Bean
    public LearnerEvidenceRepository learnerEvidenceRepository(JdbcTemplate jdbcTemplate) {
        return new LearnerEvidenceRepository(jdbcTemplate.getDataSource());
    }

    @Bean
    public KnowledgeV3Service knowledgeV3Service(LearnerModelProperties properties) {
        return new KnowledgeV3Service(properties.enabled());
    }

    @Bean
    public LearnerContextProvider learnerContextProvider(LearnerEvidenceRepository repository,
                                                         KnowledgeV3Service v3,
                                                         LearnerModelProperties properties,
                                                         CourseAccess courseAccess,
                                                         KnowledgeMapper knowledgeMapper) {
        return new JdbcLearnerContextProvider(repository, v3, properties, courseAccess, knowledgeMapper);
    }
}