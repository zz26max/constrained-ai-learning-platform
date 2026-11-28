package com.learningplatform.modules.learner.context;

/** AI 只读的 knowledge-v2 规则状态；不携带实验推断、证据明细或学生身份。 */
public record LearnerRuleContext(String knowledgePointId, String ruleState) {
}
