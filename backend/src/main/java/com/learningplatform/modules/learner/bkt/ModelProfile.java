package com.learningplatform.modules.learner.bkt;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 参数版本与来源（不可变）。参数必须可追溯到一次已审查的离线训练。
 *
 * @param profileVersion 参数版本号，例如 "bkt6-r72-synthetic-v1"
 * @param dataSource 数据来源标记，本项目恒为 "synthetic"
 * @param trainedOn 训练配置摘要（规模、种子、场景）
 * @param calibratedOnRealData 是否用真实教学数据校准；本项目恒为 false
 */
public record ModelProfile(
        String profileVersion,
        BktParameters parameters,
        String dataSource,
        String trainedOn,
        boolean calibratedOnRealData) {

    public static final String SYNTHETIC = "synthetic";

    public ModelProfile {
        if (profileVersion == null || profileVersion.isBlank()) {
            throw new IllegalArgumentException("profileVersion 不能为空");
        }
        if (!SYNTHETIC.equals(dataSource)) {
            throw new IllegalArgumentException("本轮只允许 synthetic 参数来源: " + dataSource);
        }
        if (calibratedOnRealData) {
            throw new IllegalArgumentException("本轮参数未用真实数据校准，不得标记为 true");
        }
    }

    /** 参数与来源的稳定校验和，用于审计与一致性比对。 */
    public String checksum() {
        String canonical = String.join("|",
                profileVersion,
                dataSource,
                String.format("%.12f,%.12f,%.12f,%.12f,%.12f,%.12f",
                        parameters.l0(), parameters.t(),
                        parameters.guessUnassisted(), parameters.slipUnassisted(),
                        parameters.guessHinted(), parameters.slipHinted()));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
