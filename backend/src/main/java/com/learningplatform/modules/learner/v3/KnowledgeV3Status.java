package com.learningplatform.modules.learner.v3;

/** knowledge-v3（实验性）计算状态。 */
public enum KnowledgeV3Status {
    /** 有足够有效证据且模型参数合法，返回实验性概率。 */
    AVAILABLE_EXPERIMENTAL,
    /** 有效证据不足，不输出概率（不等于掌握概率为 0）。 */
    INSUFFICIENT_EVIDENCE,
    /** 参数非法或区分度不足。 */
    INVALID_MODEL,
    /** 证据存在但全部被排除（assisted / unknown / 非当前槽位等）。 */
    UNSUPPORTED_EVIDENCE,
    /** 功能开关关闭。 */
    DISABLED
}
