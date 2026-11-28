package com.learningplatform.modules.learner.bkt;

/**
 * 冻结的实验性 BKT6 参数。
 *
 * <p>来源：R7.2 正式实验 C0-Matched（无难度、无遗忘、学生同质），seed=11，
 * 训练集 60% 学生、迭代 200 轮，收敛于第 20 轮。
 * 训练器：experiments/bkt/train.py（Java 侧复刻同一数学）。
 *
 * <p>数据来源：<b>synthetic</b>。未使用任何真实教学数据，未做真实数据校准。
 */
public final class BktModelProfiles {

    private BktModelProfiles() {}

    public static final String PROFILE_VERSION = "bkt6-r72-c0-v1";

    public static final BktParameters BKT6_R72 = new BktParameters(
            0.238511,   // L0
            0.204701,   // T
            0.140021,   // G_U
            0.106508,   // S_U
            0.290158,   // G_H
            0.076144);  // S_H

    public static final ModelProfile BKT6 = new ModelProfile(
            PROFILE_VERSION,
            BKT6_R72,
            ModelProfile.SYNTHETIC,
            "R7.2 C0-Matched seed=11 students=400 kps=5 attempts=8 iters=200",
            false);
}
