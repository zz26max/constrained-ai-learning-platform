package com.learningplatform.modules.learner.context;

import com.learningplatform.modules.auth.dto.UserDTO;

import java.util.List;

/**
 * AI 服务读取学习者状态的唯一入口。
 *
 * <p>授权基于<b>服务端可信身份</b> {@link UserDTO}（来自会话），
 * 不接受客户端自报的 requesterId。
 */
public interface LearnerContextProvider {

    LearnerContext forKnowledgePoint(UserDTO requester, String offeringId,
                                     String studentId, String knowledgePointId);

    List<LearnerContext> forKnowledgePoints(UserDTO requester, String offeringId,
                                            String studentId, List<String> knowledgePointIds);

    /** 只读取当前 knowledge-v2 规则状态，绝不运行或读取实验模型。 */
    List<LearnerRuleContext> forRuleKnowledgePoints(UserDTO requester, String offeringId,
                                                    String studentId, List<String> knowledgePointIds);
}
