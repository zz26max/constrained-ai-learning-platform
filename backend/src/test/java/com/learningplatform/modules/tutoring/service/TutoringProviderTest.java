package com.learningplatform.modules.tutoring.service;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import com.learningplatform.modules.tutoring.provider.*;
import com.learningplatform.modules.learner.ai.LearnerGuidance;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
class TutoringProviderTest {
 @Test void coursePayloadHasIndependentStrictAllowlistEvenWhenLearnerGuidanceApproved()throws Exception{
  var received=new AtomicReference<String>();
  String body=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","比较两个概念。","nextAction","review_concept")))))));
  var server=server(body,received);
  try{
   var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");
   org.springframework.test.util.ReflectionTestUtils.setField(p,"learnerGuidanceApproved",true);
   p.generate(TutoringProvider.Context.general("explain",800,List.of("concept"),"仅课程内容","You are a course-learning tutor. ","合成问题",List.of("合成讲义"),List.of("历史文本")));
   var payload=json.readTree(json.readTree(received.get()).path("messages").path(1).path("content").asText());
   var system=json.readTree(received.get()).path("messages").path(0).path("content").asText();
   assertThat(system).contains("\"mode\":\"concept\"","Allowed modes: concept").doesNotContain("debug_hint");
   var keys=new java.util.HashSet<String>(payload.propertyNames());
   assertThat(keys).containsExactlyInAnyOrder("action","hintLevel","maxOutputTokens","allowedModes","boundary","question","publicMaterials","history");
   assertThat(received.get()).doesNotContain("learnerGuidance","workspace","studentId","feedbackFocus","checkFindings","generalInstruction");
  }finally{server.stop(0);}
 }
 @Test void courseTransportDoesNotRepeatReservedProviderCall()throws Exception{
  var calls=new java.util.concurrent.atomic.AtomicInteger();
  var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/chat",exchange->{calls.incrementAndGet();exchange.sendResponseHeaders(429,-1);exchange.close();});
  server.start();
  try{
   var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");
   assertThatThrownBy(()->p.generate(TutoringProvider.Context.general("ask",800,List.of("concept"),"课程","You are a course-learning tutor. ","问题",List.of(),List.of()))).isInstanceOf(IllegalStateException.class);
   assertThat(calls.get()).isEqualTo(1);
  }finally{server.stop(0);}
 }
 @Test void learnerGuidanceRequiresSeparateApprovalAndSerializesOnlyFiniteSuggestion()throws Exception{
  var received=new AtomicReference<String>();String response=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","先观察可用空间。","nextAction","try_and_report")))))));
  var server=server(response,received);
  try{
   var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");
   p.generate(context(LearnerGuidance.FOUNDATION_REVIEW));
   var defaultPayload=json.readTree(json.readTree(received.get()).path("messages").path(1).path("content").asText());
   assertThat(defaultPayload.has("learnerGuidance")).isFalse();
   org.springframework.test.util.ReflectionTestUtils.setField(p,"learnerGuidanceApproved",true);
   p.generate(context(LearnerGuidance.FOUNDATION_REVIEW));
   var approvedPayload=json.readTree(json.readTree(received.get()).path("messages").path(1).path("content").asText());
   assertThat(approvedPayload.path("learnerGuidance").asText()).isEqualTo("FOUNDATION_REVIEW");
   assertThat(approvedPayload.path("hintLevel").asInt()).isEqualTo(1);
   assertThat(approvedPayload.has("generalInstruction")).isFalse();
   assertThat(approvedPayload.toString()).doesNotContain("studentId","knowledgePointId","ruleState","evidenceSummary","experimentalModel","probability");
  }finally{server.stop(0);}
 }
 @Test void homepageUsesSceneInstructionAndSameGeneralAllowlist()throws Exception{
  var received=new AtomicReference<String>();
  String body=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","先安排最近待办。","nextAction","review_concept")))))));
  var server=server(body,received);
  try{
   var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");
   org.springframework.test.util.ReflectionTestUtils.setField(p,"learnerGuidanceApproved",true);
   p.generate(TutoringProvider.Context.general("plan",800,List.of("concept"),"只给学习计划","You are a read-only student planning assistant. ","安排学习",List.of("合成待办"),List.of()));
   var messages=json.readTree(received.get()).path("messages");
   assertThat(messages.path(0).path("content").asText()).contains("student planning assistant","\"mode\":\"concept\"").doesNotContain("course-learning tutor","debug_hint");
   var payload=json.readTree(messages.path(1).path("content").asText());
   assertThat(payload.propertyNames()).containsExactlyInAnyOrder("action","hintLevel","maxOutputTokens","allowedModes","boundary","question","publicMaterials","history");
   assertThat(payload.path("history").size()).isZero();assertThat(payload.path("action").asText()).isEqualTo("plan");
  }finally{server.stop(0);}
 }
 final JsonMapper json=JsonMapper.builder().findAndAddModules().build();
 TutoringProvider.Context context(){return context(LearnerGuidance.GENERAL_SUPPORT);}
 TutoringProvider.Context context(LearnerGuidance guidance){return new TutoringProvider.Context("ask",1,800,List.of("concept"),TutoringService.boundary(),"如何观察布局",null,null,List.of("解释空间"),List.of(),List.of(),List.of(),guidance);}
 @Test void externalCallsRequireBothSwitchesAndCompleteConfiguration(){assertThat(new ConfiguredTutoringProvider(json,false,true,"https://example.invalid","test","model","").available()).isFalse();assertThat(new ConfiguredTutoringProvider(json,true,false,"https://example.invalid","test","model","").available()).isFalse();assertThat(new ConfiguredTutoringProvider(json,true,true,"","","model","").available()).isFalse();assertThatThrownBy(()->new ConfiguredTutoringProvider(json,false,false,"","","","").generate(context())).isInstanceOf(IllegalStateException.class);}
 @Test void configurableAdapterParsesStructuredOutputAndUsage()throws Exception{var received=new AtomicReference<String>();String response=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","先观察可用空间。","nextAction","try_and_report"))))),"usage",Map.of("prompt_tokens",20,"completion_tokens",10)));var server=server(response,received);try{var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");var output=p.generate(context());assertThat(output.content()).isEqualTo("先观察可用空间。");assertThat(output.inputTokens()).isEqualTo(20);assertThat(output.outputTokens()).isEqualTo(10);assertThat(received.get()).contains("test-model","max_tokens","800","Never provide complete solutions").doesNotContain("studentId","password_hash");}finally{server.stop(0);}}
 @Test void adapterBoundsUpstreamResponseBody()throws Exception{var server=server("x".repeat(66000),new AtomicReference<>());try{var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");assertThatThrownBy(()->p.generate(context())).isInstanceOf(IllegalStateException.class);}finally{server.stop(0);}}
 @Test void retriesOnceOnRateLimitThenSucceeds()throws Exception{var calls=new java.util.concurrent.atomic.AtomicInteger();String ok=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","先观察可用空间。","nextAction","try_and_report"))))),"usage",Map.of("prompt_tokens",5,"completion_tokens",6)));var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/chat",exchange->{int n=calls.incrementAndGet();byte[] bytes=(n==1?"{\"error\":{\"code\":\"1305\"}}":ok).getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(n==1?429:200,bytes.length);try(var output=exchange.getResponseBody()){output.write(bytes);}exchange.close();});server.start();try{var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");assertThat(p.generate(context()).content()).isEqualTo("先观察可用空间。");assertThat(calls.get()).isEqualTo(2);}finally{server.stop(0);}}
 @Test void sendsConfiguredSessionHeader()throws Exception{var received=new java.util.concurrent.atomic.AtomicReference<String>();String ok=json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",json.writeValueAsString(Map.of("mode","concept","hintLevel",1,"content","先观察可用空间。","nextAction","try_and_report"))))),"usage",Map.of("prompt_tokens",5,"completion_tokens",6)));var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/chat",exchange->{received.set(exchange.getRequestHeaders().getFirst("x-opencode-session"));byte[] bytes=ok.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);try(var output=exchange.getResponseBody()){output.write(bytes);}exchange.close();});server.start();try{var p=new ConfiguredTutoringProvider(json,true,true,"http://127.0.0.1:"+server.getAddress().getPort()+"/chat","test-only-key","test-model","");org.springframework.test.util.ReflectionTestUtils.setField(p,"sessionHeader","x-opencode-session");p.generate(context());assertThat(received.get()).isNotNull().hasSize(36);}finally{server.stop(0);}}
 HttpServer server(String response,AtomicReference<String> received)throws Exception{var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/chat",exchange->{received.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));byte[] bytes=response.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);try(var output=exchange.getResponseBody()){output.write(bytes);}exchange.close();});server.start();return server;}
}
