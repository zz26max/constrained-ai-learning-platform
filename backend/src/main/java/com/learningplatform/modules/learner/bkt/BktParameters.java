package com.learningplatform.modules.learner.bkt;

/**
 * BKT6 六参数（不可变）。学生模型实验性基线，参数来自 R7.2 离线训练（合成数据）。
 *
 * <p>语义：L0 初始掌握；T 学习转移；G 猜测；S 失误。U/H 两组分别给 G/S。
 * <p>约束：所有参数属于 (0,1)，且每组 G+S < 1（否则状态不可辨识）。
 */
public record BktParameters(
        double l0,
        double t,
        double guessUnassisted,
        double slipUnassisted,
        double guessHinted,
        double slipHinted) {

    public BktParameters {
        requireUnit("l0", l0);
        requireUnit("t", t);
        requireUnit("guessUnassisted", guessUnassisted);
        requireUnit("slipUnassisted", slipUnassisted);
        requireUnit("guessHinted", guessHinted);
        requireUnit("slipHinted", slipHinted);
        if (guessUnassisted + slipUnassisted >= 1.0) {
            throw new IllegalArgumentException("G_U + S_U 必须 < 1");
        }
        if (guessHinted + slipHinted >= 1.0) {
            throw new IllegalArgumentException("G_H + S_H 必须 < 1");
        }
    }

    private static void requireUnit(String name, double v) {
        if (!(v > 0.0 && v < 1.0) || !Double.isFinite(v)) {
            throw new IllegalArgumentException(name + " 必须是 (0,1) 内的有限值: " + v);
        }
    }

    public double guess(boolean hinted) {
        return hinted ? guessHinted : guessUnassisted;
    }

    public double slip(boolean hinted) {
        return hinted ? slipHinted : slipUnassisted;
    }

    /** 区分度：1 - G - S。接近 0 表示观测对掌握状态几乎没有区分能力。 */
    public double discrimination(boolean hinted) {
        return 1.0 - guess(hinted) - slip(hinted);
    }
}
