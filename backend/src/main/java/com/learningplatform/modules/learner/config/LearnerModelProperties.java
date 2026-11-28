package com.learningplatform.modules.learner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 学习者模型实验开关（默认全部关闭）。
 *
 * <pre>
 * learner-model:
 *   enabled: false
 *   probability-enabled: false
 * </pre>
 */
@ConfigurationProperties("learner-model")
public record LearnerModelProperties(boolean enabled, boolean probabilityEnabled) {

    public static final LearnerModelProperties DEFAULT = new LearnerModelProperties(false, false);

    public LearnerModelProperties {
        if (probabilityEnabled && !enabled) {
            throw new IllegalArgumentException("probability-enabled 不能在没有 enabled 的情况下开启");
        }
    }
}