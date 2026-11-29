package com.learningplatform.modules.tutoring.provider;
import java.util.*;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
/** Only server-approved, minimized context crosses this boundary. */
public interface TutoringProvider {
 record Context(String action,int hintLevel,int maxOutputTokens,List<String> allowedModes,String boundary,String question,String attempt,String workspace,List<String> publicMaterials,List<String> history,List<String> checkFindings,List<String> feedbackFocus,LearnerGuidance learnerGuidance,String generalInstruction) {
  public Context {if(generalInstruction==null&&learnerGuidance==null)learnerGuidance=LearnerGuidance.GENERAL_SUPPORT;}
  public Context(String action,int hintLevel,int maxOutputTokens,List<String> allowedModes,String boundary,String question,String attempt,String workspace,List<String> publicMaterials,List<String> history,List<String> checkFindings,List<String> feedbackFocus,LearnerGuidance learnerGuidance) {
   this(action,hintLevel,maxOutputTokens,allowedModes,boundary,question,attempt,workspace,publicMaterials,history,checkFindings,feedbackFocus,learnerGuidance,null);
  }
  public boolean generalLearning(){return generalInstruction!=null;}
  /** The instruction is a trusted server scene constant, not request content. */
  public static Context general(String action,int maxOutputTokens,List<String> allowedModes,String boundary,String instruction,String question,List<String> materials,List<String> history){
   if(instruction==null||instruction.isBlank())throw new IllegalArgumentException("Missing general scene instruction");
   return new Context(action,1,maxOutputTokens,allowedModes,boundary,question,null,null,materials,history,List.of(),List.of(),null,instruction);
  }
 }
 record Output(String mode,int hintLevel,String content,String nextAction,Integer inputTokens,Integer outputTokens) {}
 Output generate(Context context) throws Exception;
 boolean available();
}
