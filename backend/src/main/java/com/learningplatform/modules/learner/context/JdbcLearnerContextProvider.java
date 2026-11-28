package com.learningplatform.modules.learner.context;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.analytics.mapper.KnowledgeMapper;
import com.learningplatform.modules.analytics.service.KnowledgeService;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.bkt.BktModelProfiles;
import com.learningplatform.modules.learner.config.LearnerModelProperties;
import com.learningplatform.modules.learner.evidence.AssistanceEvent;
import com.learningplatform.modules.learner.evidence.EvidenceRecord;
import com.learningplatform.modules.learner.evidence.LearnerEvidenceRepository;
import com.learningplatform.modules.learner.v3.KnowledgeV3Result;
import com.learningplatform.modules.learner.v3.KnowledgeV3Service;
import com.learningplatform.modules.learner.v3.KnowledgeV3Status;

import java.util.List;

/**
 * 真实数据适配：answer_evidence + 已交付辅导事件 → 影子计算 → 学习者上下文。
 *
 * <h2>授权（复用现有 CourseAccess）</h2>
 * <ol>
 *   <li>{@code requester.id()} 必须等于 studentId（学生只能读自己）</li>
 *   <li>{@link CourseAccess#requireStudent} 校验有效学生身份、课程成员状态与 offering 访问权限</li>
 *   <li>知识点必须真实属于该 offering</li>
 * </ol>
 * 以上三步在模型关闭时<b>同样执行</b>，随后仍返回 knowledge-v2 规则状态。
 *
 * <h2>规则状态</h2>
 * 复用 knowledge-v2 的 {@link KnowledgeService#state}（静态方法），证据来自 {@link KnowledgeMapper#recent}。
 * knowledge-v3 <b>不替代</b> v2，只在开关打开时附加实验性推断。
 */
public class JdbcLearnerContextProvider implements LearnerContextProvider {

    private final LearnerEvidenceRepository repository;
    private final KnowledgeV3Service v3;
    private final LearnerModelProperties properties;
    private final CourseAccess courseAccess;
    private final KnowledgeMapper knowledgeMapper;

    public JdbcLearnerContextProvider(LearnerEvidenceRepository repository,
                                      KnowledgeV3Service v3,
                                      LearnerModelProperties properties,
                                      CourseAccess courseAccess,
                                      KnowledgeMapper knowledgeMapper) {
        this.repository = repository;
        this.v3 = v3;
        this.properties = properties;
        this.courseAccess = courseAccess;
        this.knowledgeMapper = knowledgeMapper;
    }

    @Override
    public LearnerContext forKnowledgePoint(UserDTO requester, String offeringId,
                                            String studentId, String knowledgePointId) {
        authorizeRequester(requester, offeringId, studentId);
        authorizeKnowledgePoint(offeringId, knowledgePointId);

        String ruleState = ruleState(studentId, offeringId, knowledgePointId);

        if (!properties.enabled()) {
            return new LearnerContext(studentId, knowledgePointId, ruleState,
                    "实验模型未启用：尚未执行模型计算", 0, 0, null,
                    KnowledgeV3Status.DISABLED.name(),
                    "LEARNER_MODEL_ENABLED=false；未计算，非零证据",
                    List.of("general_support"));
        }
        return build(studentId, offeringId, knowledgePointId, ruleState);
    }

    private void authorizeRequester(UserDTO requester, String offeringId, String studentId) {
        if (requester == null || requester.id() == null) {
            throw new SecurityException("缺少可信身份");
        }
        if (offeringId == null || studentId == null) {
            throw new IllegalArgumentException("offeringId / studentId 均不可为空");
        }
        if (!requester.id().equals(studentId)) {
            throw new SecurityException("不允许读取其他学生的学习状态");
        }
        try {
            courseAccess.requireStudent(requester, offeringId, false);
        } catch (BusinessException e) {
            throw new SecurityException("无权访问该课程: " + e.getMessage(), e);
        }
    }

    private void authorizeKnowledgePoint(String offeringId, String knowledgePointId) {
        if (knowledgePointId == null) throw new IllegalArgumentException("knowledgePointId 不可为空");
        if (!repository.knowledgePointInOffering(knowledgePointId, offeringId)) {
            throw new SecurityException("知识点不属于该课程");
        }
    }

    @Override
    public List<LearnerRuleContext> forRuleKnowledgePoints(UserDTO requester, String offeringId,
                                                           String studentId, List<String> knowledgePointIds) {
        authorizeRequester(requester, offeringId, studentId);
        if (knowledgePointIds == null || knowledgePointIds.isEmpty()) return List.of();
        return knowledgePointIds.stream().map(knowledgePointId -> {
            authorizeKnowledgePoint(offeringId, knowledgePointId);
            return new LearnerRuleContext(knowledgePointId, ruleState(studentId, offeringId, knowledgePointId));
        }).toList();
    }

    /** knowledge-v2 规则状态（真实读取，不替代）：含真实的 inProgress 查询。 */
    private String ruleState(String studentId, String offeringId, String knowledgePointId) {
        try {
            var evidence = knowledgeMapper.recent(studentId, offeringId, knowledgePointId);
            boolean inProgress = knowledgeMapper.inProgress(studentId, offeringId, knowledgePointId) > 0;
            return KnowledgeService.state(evidence == null ? List.of() : evidence, inProgress);
        } catch (RuntimeException e) {
            return "unavailable";
        }
    }

    private LearnerContext build(String studentId, String offeringId, String knowledgePointId, String ruleState) {
        List<EvidenceRecord> records = repository.evidenceFor(studentId, offeringId, knowledgePointId);
        List<String> assignmentIds = records.stream().map(EvidenceRecord::assignmentId).distinct().toList();
        List<AssistanceEvent> assists = repository.assistanceFor(studentId, assignmentIds);
        KnowledgeV3Result r = v3.computeWithAssistance(studentId, knowledgePointId, records, assists, null,
                BktModelProfiles.BKT6);
        List<String> modes = switch (r.status()) {
            case AVAILABLE_EXPERIMENTAL -> List.of("explain", "guided_question", "practice");
            case INSUFFICIENT_EVIDENCE, UNSUPPORTED_EVIDENCE -> List.of("general_support", "practice");
            case INVALID_MODEL, DISABLED -> List.of("general_support");
        };
        String note = r.status() == KnowledgeV3Status.AVAILABLE_EXPERIMENTAL
                ? "实验性推断（synthetic 参数，未经真实数据校准），不用于评分"
                : (r.unavailableReason() == null ? "模型不可用" : r.unavailableReason());
        return new LearnerContext(studentId, knowledgePointId, ruleState,
                "有效证据 " + r.observationCount() + " 条，排除 " + r.excludedObservationCount() + " 条",
                r.observationCount(), r.excludedObservationCount(), r.lastEvidenceAt(),
                r.status().name(), note, modes);
    }

    @Override
    public List<LearnerContext> forKnowledgePoints(UserDTO requester, String offeringId,
                                                   String studentId, List<String> knowledgePointIds) {
        if (knowledgePointIds == null) {
            return List.of();
        }
        return knowledgePointIds.stream()
                .map(kp -> forKnowledgePoint(requester, offeringId, studentId, kp))
                .toList();
    }
}
