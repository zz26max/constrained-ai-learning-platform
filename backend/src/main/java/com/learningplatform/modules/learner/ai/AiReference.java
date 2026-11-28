package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;

/** Clients treat refs as opaque; namespace dispatch cannot collide with general IDs. */
final class AiReference {
    private AiReference() {}
    private static final String LEGACY = "legacy:";
    static String legacy(Object id) {
        return id == null ? null : LEGACY + id;
    }
    static String requireLegacy(String ref) {
        if (ref == null || !ref.startsWith(LEGACY)) throw CourseAccess.notFound();
        return AssignmentInput.uuid(ref.substring(LEGACY.length()));
    }
}
