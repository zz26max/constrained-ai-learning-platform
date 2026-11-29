package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.tutoring.service.TutoringSafety;
import java.util.Objects;

/** Common conservative redaction plus Unicode-safe field bound for non-assignment data. */
final class GeneralAiText {
    private GeneralAiText(){}
    static String safe(String text,int limit){
        String cleaned=TutoringSafety.redact(Objects.toString(text,""),true);
        return cleaned.codePointCount(0,cleaned.length())<=limit?cleaned:cleaned.substring(0,cleaned.offsetByCodePoints(0,limit));
    }
}
