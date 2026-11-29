package com.learningplatform.modules.tutoring.provider;
import java.util.*;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
/** Only server-approved, minimized context crosses this boundary. */
public interface TutoringProvider {
 record Context(String action,int hintLevel,int maxOutputTokens,List<String> allowedModes,String boundary,String question,String attempt,String workspace,List<String> publicMaterials,List<String> history,List<String> checkFindings,List<String> feedbackFocus,LearnerGuidance learnerGuidance,boolean courseLearning) {
  public Context {if(!courseLearning&&learnerGuidance==null)learnerGuidance=LearnerGuidance.GENERAL_SUPPORT;}
  public Context(String action,int hintLevel,int maxOutputTokens,List<String> allowedModes,String boundary,String question,String attempt,String workspace,List<String> publicMaterials,List<String> history,List<String> checkFindings,List<String> feedbackFocus,LearnerGuidance learnerGuidance) {
   this(action,hintLevel,maxOutputTokens,allowedModes,boundary,question,attempt,workspace,publicMaterials,history,checkFindings,feedbackFocus,learnerGuidance,false);
  }
  public static Context course(String action,int maxOutputTokens,List<String> allowedModes,String boundary,String question,List<String> materials,List<String> history){
   return new Context(action,1,maxOutputTokens,allowedModes,boundary,question,null,null,materials,history,List.of(),List.of(),null,true);
  }
 }
 record Output(String mode,int hintLevel,String content,String nextAction,Integer inputTokens,Integer outputTokens) {}
 Output generate(Context context) throws Exception;
 boolean available();
}
