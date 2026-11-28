package com.learningplatform.modules.learner.v3;

import com.learningplatform.modules.learner.bkt.LearnerState;

import java.time.Instant;
import java.util.List;

/**
 * knowledge-v3 影子计算结果。仅用于实验与演示，不参与任何评分或教学决策。
 *
 * <p>注意：{@code probability} 是模型参数下的状态推断，<b>不是</b>学生能力评分；
 * 没有记录不等于掌握概率为 0。
 */
public record KnowledgeV3Result(
        String studentId,
        String knowledgePointId,
        String modelVersion,
        String parameterProfileVersion,
        String dataSource,
        int observationCount,
        int excludedObservationCount,
        Instant lastEvidenceAt,
        double posterior,
        double nextPrior,
        KnowledgeV3Status status,
        String unavailableReason,
        List<String> exclusionReasons) {

    public static KnowledgeV3Result of(LearnerState state,
                                       String modelVersion,
                                       String profileVersion,
                                       String dataSource,
                                       int excluded,
                                       KnowledgeV3Status status,
                                       String reason,
                                       List<String> exclusionReasons) {
        // 不可用状态不向消费方暴露可误用的概率（唯一出口处屏蔽）
        boolean usable = status == KnowledgeV3Status.AVAILABLE_EXPERIMENTAL;
        return new KnowledgeV3Result(
                state.studentId(), state.knowledgePointId(), modelVersion, profileVersion, dataSource,
                state.observationCount(), excluded, state.lastObservationAt(),
                usable ? state.posteriorAfterAnswer() : Double.NaN,
                usable ? state.nextPrior() : Double.NaN,
                status, reason, exclusionReasons);
    }
}
