package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.model.AssignmentRows.Assignment;
import org.springframework.stereotype.Component;

/**
 * 场景推导：由服务端根据身份、课程权限、业务对象归属与任务状态确认实际场景。
 *
 * <p>客户端不传入场景字符串；这里只做推导，不做授权判定（授权仍由 {@code CourseAccess} 负责）。
 * 当前仅启用已授权学生的作业辅导。不能确认场景时返回 null，不推导为其他学习场景。
 */
@Component
public class AiScenarioResolver {

    /**
     * 异步执行阶段的场景复核：worker 只有学生标识与业务对象，不构造伪身份。
     */
    public AiScenario resolveForStudentRequest(Assignment assignment, boolean studentOwns) {
        return assignment != null && studentOwns && "published".equals(assignment.status())
                ? AiScenario.ASSIGNMENT_TUTORING : null;
    }

    /**
     * 推导作业相关场景。
     *
     * @param user          服务端可信身份
     * @param assignment    业务对象
     * @param studentOwns   是否为本人的可作答作业（由调用方通过既有授权/归属校验得出）
     */
    public AiScenario resolveForAssignment(UserDTO user, Assignment assignment, boolean studentOwns) {
        if (user == null || user.roles() == null || !user.roles().contains("student")) {
            return null;
        }
        // studentOwns 来源是具体教学班的学生权限，而非平台角色自行推断。
        return resolveForStudentRequest(assignment, studentOwns);
    }
}
