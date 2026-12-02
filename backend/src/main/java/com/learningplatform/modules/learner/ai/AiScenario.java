package com.learningplatform.modules.learner.ai;

/**
 * 全站 AI 助教场景。
 *
 * <p>场景<b>不是</b>前端传入的字符串：服务端必须根据用户身份、课程权限、
 * 任务状态和业务对象确认实际可用场景。
 */
public enum AiScenario {
    /** General student conversation without business data. */
    STUDENT_CHAT,
    /** 学习首页：学习规划、任务安排。 */
    LEARNING_HOME,
    /** 课程学习：知识讲解、举例、理解检查。 */
    COURSE_LEARNING,
    /** 作业辅导：错误诊断、分级提示、有限辅导（受限最严）。 */
    ASSIGNMENT_TUTORING,
    /** 作业复盘：错题复盘、反馈解释、迁移练习。 */
    ASSIGNMENT_REVIEW,
    /** 学习记录：证据解读、复习建议。 */
    LEARNING_ANALYTICS,
    /** 教师端：班级分析、共性错误（后续阶段）。 */
    TEACHER_ANALYTICS;

    /** 是否属于评价进行中的受限场景（不允许完整解答与代码块）。 */
    public boolean isAssessmentRestricted() {
        return this == ASSIGNMENT_TUTORING;
    }
}
