package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;
import java.util.Map;
import java.util.Set;

/** Untrusted business reference, not an authorized scene or a quota key. */
public record AiScopeRef(String scopeType, String objectId, String offeringId) {
    public AiScopeRef {
        switch (scopeType == null ? "" : scopeType) {
            case "studentChat", "studentHome", "studentRecordsSummary" -> {
                if (objectId != null || offeringId != null) throw AssignmentInput.invalid();
            }
            case "courseChapter", "courseResource" -> {
                AssignmentInput.uuid(objectId);
                if (offeringId != null) AssignmentInput.uuid(offeringId);
            }
            case "assignmentWork", "courseOffering", "publishedReview",
                 "studentRecords", "teacherOfferingAnalytics" -> {
                AssignmentInput.uuid(objectId);
                if (offeringId != null) throw AssignmentInput.invalid();
            }
            default -> throw AssignmentInput.invalid();
        }
    }

    public static AiScopeRef from(Map<?, ?> input) {
        if (!Set.of("scopeType", "objectId", "offeringId").containsAll(input.keySet()))
            throw AssignmentInput.invalidRequest();
        return new AiScopeRef(asString(input.get("scopeType")), asString(input.get("objectId")),
                asString(input.get("offeringId")));
    }

    private static String asString(Object value) {
        if (value == null) return null;
        if (value instanceof String s) return s;
        throw AssignmentInput.invalid();
    }

    /** Describes a candidate only; actual assignment access uses the existing business service. */
    public AiScenario candidate(UserDTO user) {
        CourseAccess.role(user, "teacherOfferingAnalytics".equals(scopeType) ? "teacher" : "student");
        return switch (scopeType) {
            case "studentChat" -> AiScenario.STUDENT_CHAT;
            case "studentHome" -> AiScenario.LEARNING_HOME;
            case "courseOffering", "courseChapter", "courseResource" -> AiScenario.COURSE_LEARNING;
            case "assignmentWork" -> AiScenario.ASSIGNMENT_TUTORING;
            case "publishedReview" -> AiScenario.ASSIGNMENT_REVIEW;
            case "studentRecords", "studentRecordsSummary" -> AiScenario.LEARNING_ANALYTICS;
            case "teacherOfferingAnalytics" -> AiScenario.TEACHER_ANALYTICS;
            default -> throw AssignmentInput.invalid();
        };
    }
}
