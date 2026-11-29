package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;

/** Clients treat refs as opaque; namespace dispatch cannot collide with general IDs. */
final class AiReference {
    private AiReference() {}
    private static final String LEGACY = "legacy:";
    private static final String GENERAL = "general:";
    static String legacy(Object id) {
        return id == null ? null : LEGACY + id;
    }
    static String requireLegacy(String ref) {
        if (ref == null || !ref.startsWith(LEGACY)) throw CourseAccess.notFound();
        return AssignmentInput.uuid(ref.substring(LEGACY.length()));
    }
    static String general(Object id) { return id==null?null:GENERAL+id; }
    static String requireGeneral(String ref) {
        if (ref==null || !ref.startsWith(GENERAL)) throw CourseAccess.notFound();
        return AssignmentInput.uuid(ref.substring(GENERAL.length()));
    }
}
