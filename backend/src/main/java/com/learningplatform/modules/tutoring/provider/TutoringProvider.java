package com.learningplatform.modules.tutoring.provider;
import java.util.*;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
/** Only server-approved, minimized context crosses this boundary. */
public interface TutoringProvider {
 record Context(String action,int hintLevel,int maxOutputTokens,List<String> allowedModes,String boundary,String question,String attempt,String workspace,List<String> publicMaterials,List<String> history,List<String> checkFindings,List<String> feedbackFocus,LearnerGuidance learnerGuidance) {
  public Context {if(learnerGuidance==null)learnerGuidance=LearnerGuidance.GENERAL_SUPPORT;}
 }
 record Output(String mode,int hintLevel,String content,String nextAction,Integer inputTokens,Integer outputTokens) {}
 Output generate(Context context) throws Exception;
 boolean available();
}
