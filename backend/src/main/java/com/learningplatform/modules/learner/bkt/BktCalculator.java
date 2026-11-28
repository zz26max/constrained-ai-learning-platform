package com.learningplatform.modules.learner.bkt;

import java.util.List;

/**
 * BKT6 数学计算。纯函数、无状态、不访问数据库、不调用 LLM。
 *
 * <p>顺序约定（与 Python 参考实现 r7_1_lib 一致）：
 * 先验 → 用<b>本次</b>观测的 G/S 过滤 → 后验 → 学习转移 → 下一次先验。
 * 预测下一次答对时，提示分组使用<b>历史</b>比例（不得使用未来分组）。
 */
public final class BktCalculator {

    private BktCalculator() {}

    public static double filterCorrect(double p, double g, double s) {
        double num = p * (1.0 - s);
        double den = num + (1.0 - p) * g;
        return den <= 0.0 ? Double.NaN : num / den;
    }

    public static double filterWrong(double p, double g, double s) {
        double num = p * s;
        double den = num + (1.0 - p) * (1.0 - g);
        return den <= 0.0 ? Double.NaN : num / den;
    }

    public static double transition(double posterior, double t) {
        return posterior + (1.0 - posterior) * t;
    }

    /** 下一次答对概率；hintFraction 为历史提示比例。 */
    public static double predictNextCorrect(double prior, BktParameters p, double hintFraction) {
        double s = p.slipUnassisted() * (1 - hintFraction) + p.slipHinted() * hintFraction;
        double g = p.guessUnassisted() * (1 - hintFraction) + p.guessHinted() * hintFraction;
        return prior * (1.0 - s) + (1.0 - prior) * g;
    }

    /**
     * 按时间顺序重放序列，逐步计算四个数值。
     *
     * @throws IllegalArgumentException 序列为空
     */
    public static LearnerState replay(List<BktObservation> observations, BktParameters p) {
        if (observations == null || observations.isEmpty()) {
            throw new IllegalArgumentException("observations 不能为空");
        }
        double prior = p.l0();
        int hinted = 0;
        double priorBefore = Double.NaN;
        double posterior = Double.NaN;
        for (int i = 0; i < observations.size(); i++) {
            BktObservation o = observations.get(i);
            priorBefore = prior;
            double g = p.guess(o.hinted());
            double s = p.slip(o.hinted());
            posterior = o.correct() ? filterCorrect(prior, g, s) : filterWrong(prior, g, s);
            if (o.hinted()) {
                hinted++;
            }
            prior = transition(posterior, p.t());
        }
        BktObservation last = observations.get(observations.size() - 1);
        double hintFraction = (double) hinted / observations.size();
        double nextCorrect = predictNextCorrect(prior, p, hintFraction);
        return new LearnerState(
                last.studentId(),
                last.knowledgePointId(),
                observations.size(),
                last.occurredAt(),
                priorBefore,
                posterior,
                prior,
                nextCorrect);
    }
}
