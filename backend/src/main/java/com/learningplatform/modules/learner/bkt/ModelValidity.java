package com.learningplatform.modules.learner.bkt;

import java.util.List;

/**
 * 模型有效性检查结果。任一硬性失败都会阻止概率输出，但不应阻止规则状态（knowledge-v2）继续工作。
 */
public record ModelValidity(boolean usable, List<String> failures, List<String> warnings) {

    /** 判定阈值：G+S ≥ 0.90 时观测几乎无区分能力（工程启发式，未经真实数据标定）。 */
    public static final double DISCRIMINATION_FLOOR = 0.10;
    public static final int MIN_OBSERVATIONS = 3;

    public static ModelValidity check(BktParameters p, int observationCount) {
        List<String> failures = new java.util.ArrayList<>();
        List<String> warnings = new java.util.ArrayList<>();

        if (p.discrimination(false) < DISCRIMINATION_FLOOR) {
            failures.add("U 组区分度不足 (1-G-S=" + p.discrimination(false) + ")");
        }
        if (p.discrimination(true) < DISCRIMINATION_FLOOR) {
            failures.add("H 组区分度不足 (1-G-S=" + p.discrimination(true) + ")");
        }
        if (p.l0() >= 0.95) {
            failures.add("L0 过高 (=" + p.l0() + ")，模型退化为恒掌握");
        }
        if (observationCount < MIN_OBSERVATIONS) {
            failures.add("有效观测不足 (" + observationCount + " < " + MIN_OBSERVATIONS + ")");
        }
        if (!Double.isFinite(p.t()) || p.t() > 0.8) {
            warnings.add("T 异常大 (=" + p.t() + ")，可能吸收了未建模因素");
        }
        return new ModelValidity(failures.isEmpty(), List.copyOf(failures), List.copyOf(warnings));
    }
}
