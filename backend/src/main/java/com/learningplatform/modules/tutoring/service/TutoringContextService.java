package com.learningplatform.modules.tutoring.service;

import com.learningplatform.common.exception.BusinessException;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.courses.model.AssignmentRows.Assignment;
import com.learningplatform.modules.courses.service.CourseAccess;
import com.learningplatform.modules.learner.ai.AiContext;
import com.learningplatform.modules.learner.ai.AiScenario;
import com.learningplatform.modules.learner.context.LearnerContextProvider;
import com.learningplatform.modules.learner.context.LearnerRuleContext;
import com.learningplatform.modules.tutoring.mapper.TutoringMapper;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.learningplatform.modules.tutoring.mapper.TutoringSql.ASSIGNMENT_LEARNER_POINTS;

/**
 * 异步辅导的内部上下文。请求中的 studentId 来自已经受理并持久化的本人请求；
 * 每次读取前从身份库重新确认账户与当前教学班学生权限。
 */
@Component
public class TutoringContextService {
    private final UserMapper users;
    private final CourseAccess access;
    private final TutoringMapper tutoring;
    private final LearnerContextProvider learners;

    public TutoringContextService(UserMapper users, CourseAccess access, TutoringMapper tutoring,
                                  LearnerContextProvider learners) {
        this.users = users;
        this.access = access;
        this.tutoring = tutoring;
        this.learners = learners;
    }

    private Optional<UserDTO> authorizedStudent(String studentId, Assignment assignment) {
        if (studentId == null || assignment == null || !"published".equals(assignment.status())) {
            return Optional.empty();
        }
        var identity = users.findActiveIdentityById(studentId);
        if (identity.isEmpty() || !studentId.equals(identity.get().id())) return Optional.empty();
        try {
            access.requireStudent(identity.get(), assignment.offeringId(), true);
            return identity;
        } catch (BusinessException denied) {
            return Optional.empty();
        }
    }

    boolean isAuthorized(String studentId, Assignment assignment) {
        return authorizedStudent(studentId, assignment).isPresent();
    }

    AiContext assemble(String studentId, Assignment assignment, AiScenario scenario,
                       List<Map<String, Object>> citations) {
        if (scenario != AiScenario.ASSIGNMENT_TUTORING) {
            return context(studentId, assignment, scenario, false, List.of(), List.of(), List.of());
        }
        var identity = authorizedStudent(studentId, assignment);
        if (identity.isEmpty()) {
            return context(studentId, assignment, scenario, false, List.of(), List.of(), List.of());
        }
        // 只保留本作业的关联知识点 ID，按稳定顺序限定读取成本。
        List<String> sourceIds = citations.stream().map(row -> row.get("resourceId"))
                .filter(String.class::isInstance).map(String.class::cast).distinct().toList();
        List<String> points = List.of();
        try {
            points = tutoring.list(ASSIGNMENT_LEARNER_POINTS, assignment.id(), assignment.offeringId()).stream()
                    .map(row -> row.get("id")).filter(String.class::isInstance).map(String.class::cast)
                    .distinct().limit(5).toList();
            if (points.isEmpty()) {
                return context(studentId, assignment, scenario, true, List.of(), List.of(), sourceIds);
            }
            var rules = learners.forRuleKnowledgePoints(identity.get(), assignment.offeringId(), studentId, points);
            // 只消费与本次服务端请求逐点对应的结果；缺失或不一致时不作学习判断。
            if (rules == null || !points.equals(rules.stream().map(LearnerRuleContext::knowledgePointId).toList())) {
                return context(studentId, assignment, scenario, true, List.of(), points, sourceIds);
            }
            return context(studentId, assignment, scenario, true, rules, points, sourceIds);
        } catch (SecurityException denied) {
            return context(studentId, assignment, scenario, false, List.of(), List.of(), List.of());
        } catch (RuntimeException unavailable) {
            // 可选的规则状态暂不可用时，维持正常的非个性化辅导，不伪造诊断。
            // 不记录原始异常或学生上下文。
            return context(studentId, assignment, scenario, true, List.of(), points, sourceIds);
        }
    }

    private static AiContext context(String studentId, Assignment assignment, AiScenario scenario, boolean accessible,
                                     List<LearnerRuleContext> rules, List<String> points, List<String> citations) {
        return new AiContext(studentId, assignment == null ? null : assignment.offeringId(), scenario, accessible,
                assignment == null ? null : assignment.id(), assignment == null ? null : assignment.status(),
                accessible && scenario == AiScenario.ASSIGNMENT_TUTORING, rules, points, citations);
    }
}
