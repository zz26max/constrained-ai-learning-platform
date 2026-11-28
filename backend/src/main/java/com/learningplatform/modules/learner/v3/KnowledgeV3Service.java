package com.learningplatform.modules.learner.v3;

import com.learningplatform.modules.learner.bkt.BktCalculator;
import com.learningplatform.modules.learner.bkt.LearnerState;
import com.learningplatform.modules.learner.bkt.ModelProfile;
import com.learningplatform.modules.learner.bkt.ModelValidity;
import com.learningplatform.modules.learner.evidence.EvidenceAdapter;
import com.learningplatform.modules.learner.evidence.EvidenceRecord;

import java.util.List;

/**
 * knowledge-v3 影子计算服务（实验性，无副作用）。
 *
 * <p>约束：
 * <ul>
 *   <li>不写数据库、不发消息、不调用 LLM</li>
 *   <li>不替代 knowledge-v2；v2 的规则状态继续作为默认读取路径</li>
 *   <li>开关默认关闭；关闭时返回 {@link KnowledgeV3Status#DISABLED}</li>
 *   <li>同一输入必得同一输出（纯函数）</li>
 * </ul>
 */
public class KnowledgeV3Service {

    public static final String MODEL_VERSION = "bkt6-r72";

    private final boolean enabled;

    public KnowledgeV3Service(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    /**
     * 计算某个学生在某个知识点上的影子状态。
     *
     * @param records 该学生该知识点的全部证据（调用方负责按权限与范围过滤）
     */
    public KnowledgeV3Result compute(String studentId,
                                     String knowledgePointId,
                                     List<EvidenceRecord> records,
                                     ModelProfile profile) {
        return computeWithAssistance(studentId, knowledgePointId, records, List.of(), null, profile);
    }

    /**
     * 带时序语义的入口：提示事件用于证明"提示先于作答"，asOf 用于历史截面。
     */
    public KnowledgeV3Result computeWithAssistance(String studentId,
                                             String knowledgePointId,
                                             List<EvidenceRecord> records,
                                             List<com.learningplatform.modules.learner.evidence.AssistanceEvent> assistanceEvents,
                                             java.time.Instant asOf,
                                             ModelProfile profile) {
        // 无可信证据版本历史：任何历史截面请求都必须安全降级，不得返回可用历史概率
        if (asOf != null) {
            return KnowledgeV3Result.of(LearnerState.empty(null), MODEL_VERSION,
                    profile.profileVersion(), profile.dataSource(), 0,
                    KnowledgeV3Status.UNSUPPORTED_EVIDENCE,
                    "历史截面不可恢复：系统不保存证据版本历史",
                    List.of("HISTORY_NOT_RECOVERABLE"));
        }
        EvidenceAdapter.Adapted adapted = EvidenceAdapter.adapt(records, assistanceEvents, null);
        int excluded = adapted.excluded().size();
        List<String> exclusionReasons = adapted.excluded().stream()
                .map(EvidenceAdapter.Excluded::reason)
                .distinct()
                .toList();

        if (!enabled) {
            return KnowledgeV3Result.of(LearnerState.empty(null), MODEL_VERSION,
                    profile.profileVersion(), profile.dataSource(), excluded,
                    KnowledgeV3Status.DISABLED, "LEARNER_MODEL_ENABLED=false", exclusionReasons);
        }

        ModelValidity validity = ModelValidity.check(profile.parameters(), adapted.observations().size());
        if (!adapted.observations().isEmpty()) {
            ModelValidity structural = ModelValidity.check(profile.parameters(), Integer.MAX_VALUE);
            if (!structural.usable()) {
                return KnowledgeV3Result.of(LearnerState.empty(null), MODEL_VERSION,
                        profile.profileVersion(), profile.dataSource(), excluded,
                        KnowledgeV3Status.INVALID_MODEL,
                        String.join("; ", structural.failures()), exclusionReasons);
            }
            LearnerState state = BktCalculator.replay(adapted.observations(), profile.parameters());
            if (!validity.usable()) {
                return KnowledgeV3Result.of(state, MODEL_VERSION, profile.profileVersion(),
                        profile.dataSource(), excluded,
                        KnowledgeV3Status.INSUFFICIENT_EVIDENCE,
                        String.join("; ", validity.failures()), exclusionReasons);
            }
            return KnowledgeV3Result.of(state, MODEL_VERSION, profile.profileVersion(),
                    profile.dataSource(), excluded,
                    KnowledgeV3Status.AVAILABLE_EXPERIMENTAL, null, exclusionReasons);
        }

        KnowledgeV3Status status = records == null || records.isEmpty()
                ? KnowledgeV3Status.INSUFFICIENT_EVIDENCE
                : KnowledgeV3Status.UNSUPPORTED_EVIDENCE;
        String reason = status == KnowledgeV3Status.INSUFFICIENT_EVIDENCE
                ? "无任何证据记录"
                : "全部证据被排除: " + String.join(",", exclusionReasons);
        return KnowledgeV3Result.of(LearnerState.empty(null), MODEL_VERSION,
                profile.profileVersion(), profile.dataSource(), excluded, status, reason, exclusionReasons);
    }
}
