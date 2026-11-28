package com.learningplatform.modules.learner.bkt;

import java.time.Instant;
import java.util.List;

/**
 * 学习状态（不可变）。显式区分四个数值，禁止统称"掌握度"。
 *
 * @param priorBeforeAnswer 本次作答前的先验
 * @param posteriorAfterAnswer 本次作答后的过滤后验
 * @param nextPrior 下一次作答前的先验（= 本次后验 + 学习转移）
 * @param nextCorrectProbability 下一次答对的预测概率（提示分组未知时按历史比例混合）
 */
public record LearnerState(
        String studentId,
        String knowledgePointId,
        int observationCount,
        Instant lastObservationAt,
        double priorBeforeAnswer,
        double posteriorAfterAnswer,
        double nextPrior,
        double nextCorrectProbability) {

    public static LearnerState empty(LiveStatus status) {
        return new LearnerState(null, null, 0, null, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
    }

    public enum LiveStatus { AVAILABLE_EXPERIMENTAL, INSUFFICIENT_EVIDENCE, INVALID_MODEL, UNSUPPORTED_EVIDENCE, DISABLED }

    public record Sequence(List<BktObservation> observations, LearnerState state) {}
}
