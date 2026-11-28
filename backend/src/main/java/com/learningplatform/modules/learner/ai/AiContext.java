package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.learner.context.LearnerRuleContext;

import java.util.List;

/**
 * 服务端内部 AI 助教上下文。不可直接序列化给生成供应商。
 *
 * @param userId 当前用户
 * @param offeringId 当前教学班
 * @param scenario 服务端确认的场景
 * @param accessible 当前用户是否可访问该课程
 * @param assignmentId 相关作业（可空）
 * @param assignmentStatus 作业状态（可空）
 * @param assessmentInProgress 是否有进行中的评价任务
 * @param learnerRules 只读规则状态，不含模型概率或证据明细
 * @param knowledgePoints 相关知识点
 * @param citations 授权资料引用
 */
public record AiContext(
        String userId,
        String offeringId,
        AiScenario scenario,
        boolean accessible,
        String assignmentId,
        String assignmentStatus,
        boolean assessmentInProgress,
        List<LearnerRuleContext> learnerRules,
        List<String> knowledgePoints,
        List<String> citations) {

    public AiContext {
        learnerRules = learnerRules == null ? List.of() : List.copyOf(learnerRules);
        knowledgePoints = knowledgePoints == null ? List.of() : List.copyOf(knowledgePoints);
        citations = citations == null ? List.of() : List.copyOf(citations);
    }
}
