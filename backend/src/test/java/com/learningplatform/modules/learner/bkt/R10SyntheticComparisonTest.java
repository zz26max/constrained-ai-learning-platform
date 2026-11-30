package com.learningplatform.modules.learner.bkt;

import com.learningplatform.modules.analytics.mapper.KnowledgeMapper.Evidence;
import com.learningplatform.modules.analytics.service.KnowledgeService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Research-only synthetic next-answer benchmark. Uses the production pure BKT calculator and
 * knowledge-v2 state rule; does not train or change either production algorithm.
 */
class R10SyntheticComparisonTest {
    private static final int KPS=5,STEPS=8;
    private static final int CALIBRATION_STUDENTS=160,TEST_STUDENTS=240,BOOTSTRAPS=1000;
    private static final long[] SEEDS={1011,1022,1033,1044,1055}; // disjoint from archived R7.2 seeds
    private static final double L0=.25,T=.20,GU=.15,SU=.10,GH=.30,SH=.08,HINT_RATE=.40;
    private static final BktParameters FROZEN=BktModelProfiles.BKT6_R72;
    // Mechanism ablation, not a fitted BKT4: freeze L0/T and pool emissions using the declared generator rate.
    private static final double POOLED_G=FROZEN.guessUnassisted()*(1-HINT_RATE)+FROZEN.guessHinted()*HINT_RATE;
    private static final double POOLED_S=FROZEN.slipUnassisted()*(1-HINT_RATE)+FROZEN.slipHinted()*HINT_RATE;
    private static final BktParameters POOLED=new BktParameters(FROZEN.l0(),FROZEN.t(),POOLED_G,POOLED_S,POOLED_G,POOLED_S);
    private static final String BKT="frozen_bkt6",POOL="pooled_emissions_ablation",RULE="calibrated_knowledge_v2_proxy",
            FROZEN_RULE="matched_calibrated_knowledge_v2_proxy",
            GLOBAL="calibration_global_rate",RECENT="historical_correctness";
    private static final List<String> METHODS=List.of(BKT,POOL,RULE,FROZEN_RULE,GLOBAL,RECENT);
    private static final List<String> STATES=List.of("basically_mastered","needs_practice","learning","insufficient_evidence");
    private record Scenario(String name,double forgetting,double difficulty,double heterogeneity){}
    private static final List<Scenario> SCENARIOS=List.of(new Scenario("matched",0,0,0),
            new Scenario("forgetting",.08,0,0),new Scenario("combined",.08,.5,.15));
    private record Attempt(boolean correct,boolean hinted){}
    private record Sequence(String student,String kp,List<Attempt> attempts){}
    private record Forecast(double bkt,double pooled,String state,double recent){}
    private record Target(String student,boolean correct,Forecast prediction){}
    private record Observation(String student,boolean correct,double probability){}
    private record Count(int n,int correct){
        Count add(boolean outcome){return new Count(n+1,correct+(outcome?1:0));}
        double smoothed(){return (correct+1.0)/(n+2.0);}
    }
    private record Metric(int n,int positives,double auc,double brier,double logLoss,double ece){}
    private record Interval(double difference,double lower,double upper,int replicates){}
    private record Comparison(String comparedTo,Interval brier,Interval logLoss){}
    private record Run(String scenario,long seed,int calibrationStudents,int testStudents,int calibrationTargets,
                       int testTargets,Map<String,Count> calibrationByState,Map<String,Double> ruleProbability,
                       Map<String,Count> matchedCalibrationByState,Map<String,Double> matchedRuleProbability,
                       Map<String,Count> testByState,Map<String,Metric> metrics,List<Comparison> comparisons){}

    @Test void prefixOnlyAndKnownRuleSemantics(){
        var a=new Sequence("qa","kp",List.of(new Attempt(true,false),new Attempt(true,true),new Attempt(false,false)));
        var b=new Sequence("qa","kp",List.of(new Attempt(true,false),new Attempt(true,true),new Attempt(true,true)));
        assertThat(forecast(a,2)).isEqualTo(forecast(b,2)); // next outcome AND next hint change; prediction cannot.
        assertThat(forecast(a,1).state()).isEqualTo("insufficient_evidence");
        assertThat(forecast(a,2).state()).isEqualTo("basically_mastered");
        var c=new Sequence("qa","kp",List.of(new Attempt(true,false),new Attempt(false,false),new Attempt(true,false)));
        assertThat(forecast(c,2).state()).isEqualTo("needs_practice");
        var dev=generate("cal",7,4,SCENARIOS.getFirst(),items(99));
        var test=generate("test",8,4,SCENARIOS.getFirst(),items(99));
        assertThat(dev).isEqualTo(generate("cal",7,4,SCENARIOS.getFirst(),items(99)));
        assertThat(dev.stream().map(Sequence::student).distinct().toList())
                .doesNotContainAnyElementsOf(test.stream().map(Sequence::student).distinct().toList());
        assertThat(targets(dev)).hasSize(4*KPS*(STEPS-1));
    }

    @Test void metricsHandleTiesAndBootstrapIsDeterministic(){
        var tied=List.of(new Observation("a",true,.5),new Observation("b",false,.5));
        assertThat(metrics(tied).auc()).isEqualTo(.5);
        assertThat(metrics(tied).brier()).isEqualTo(.25);
        var perfectRank=List.of(new Observation("a",true,.8),new Observation("b",false,.2));
        assertThat(metrics(perfectRank).auc()).isEqualTo(1.0);
        var diff=paired(perfectRank,tied,7,false,10);
        assertThat(diff.difference()).isLessThan(0);
        assertThat(diff).isEqualTo(paired(perfectRank,tied,7,false,10));
    }

    @Test void boundedBenchmarkAndOptionalFullArtifact()throws Exception{
        // Regular regression remains small; the full data size is an explicit offline research action.
        String output=System.getProperty("r10.synthetic.output");
        if(output==null||output.isBlank()){
            Run smoke=run(SCENARIOS.getFirst(),SEEDS[0],12,16,20);
            assertRun(smoke,12,16);
            return;
        }
        var results=new ArrayList<Run>();
        for(var scenario:SCENARIOS)for(long seed:SEEDS){
            var run=run(scenario,seed,CALIBRATION_STUDENTS,TEST_STUDENTS,BOOTSTRAPS);
            assertRun(run,CALIBRATION_STUDENTS,TEST_STUDENTS);results.add(run);
        }
        assertThat(results).hasSize(15);
        var report=new LinkedHashMap<String,Object>();
        report.put("dataSource","synthetic");report.put("researchOnly",true);
        report.put("generator","R10 own deterministic Java generator inspired by archived R7.2; not the identical Python trajectories");
        report.put("seeds",SEEDS);report.put("profile",BktModelProfiles.PROFILE_VERSION);
        report.put("frozenParameters",FROZEN);report.put("pooledParameters",POOLED);
        var truth=new LinkedHashMap<String,Double>();truth.put("l0",L0);truth.put("t",T);
        truth.put("guessU",GU);truth.put("slipU",SU);truth.put("guessH",GH);truth.put("slipH",SH);
        truth.put("hintRate",HINT_RATE);truth.put("difficultyRange",.2);report.put("truth",truth);
        report.put("scenarios",SCENARIOS);report.put("knowledgePointsPerStudent",KPS);
        report.put("attemptsPerPoint",STEPS);report.put("firstAttemptExcluded",true);
        report.put("calibrationAndTestDisjoint",true);report.put("target","next generated binary response, not latent mastery");
        report.put("ruleProxy","past synthetic correctness -> proxy teacher meets_expectation/needs_practice; last 3 distinct tasks, no in-progress flag; Laplace calibration on independent synthetic calibration students only");
        report.put("matchedRuleSensitivity","post-hoc portability sensitivity: use matched-scenario calibration for each seed, frozen across all scenarios; no scenario-local or held-out calibration");
        report.put("ablation","pool frozen G/S at declared 0.4 hint rate, keep L0/T fixed; not fitted BKT4");
        report.put("bootstrapUnit","test student; paired loss differences BKT6 minus comparator, negative is lower loss; percentile interval within each seed");
        report.put("runs",results);
        report.put("means",aggregate(results));
        var file=Path.of(output).toAbsolutePath();
        Files.createDirectories(file.getParent());
        Files.writeString(file,JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(report)+"\n");
        System.out.println("R10 synthetic benchmark: "+results.size()+" runs / "+results.stream().mapToInt(Run::testTargets).sum()+" held-out predictions");
    }

    private static void assertRun(Run run,int cal,int test){
        assertThat(run.calibrationTargets()).isEqualTo(cal*KPS*(STEPS-1));
        assertThat(run.testTargets()).isEqualTo(test*KPS*(STEPS-1));
        assertThat(run.metrics()).containsOnlyKeys(METHODS.toArray(String[]::new));
        for(var m:run.metrics().values()) {
            assertThat(m.n()).isEqualTo(run.testTargets());
            assertThat(m.auc()).isBetween(0.0,1.0);assertThat(m.brier()).isBetween(0.0,1.0);
            assertThat(m.ece()).isBetween(0.0,1.0);assertThat(m.logLoss()).isGreaterThanOrEqualTo(0);
        }
        assertThat(run.testByState().values().stream().mapToInt(Count::n).sum()).isEqualTo(run.testTargets());
        assertThat(run.testByState().get("learning").n()).isZero();
        assertThat(run.matchedCalibrationByState().values().stream().mapToInt(Count::n).sum()).isEqualTo(run.calibrationTargets());
        if(run.scenario().equals("matched")){
            assertThat(run.ruleProbability()).isEqualTo(run.matchedRuleProbability());
            assertThat(run.metrics().get(RULE)).isEqualTo(run.metrics().get(FROZEN_RULE));
        }
    }

    private static Run run(Scenario scenario,long seed,int cal,int test,int bootstrap){
        var random=new SplittableRandom(seed);
        var itemDifficulty=items(random.nextLong());
        long calibrationSeed=random.nextLong();
        var dev=generate("cal",calibrationSeed,cal,scenario,itemDifficulty);
        var heldOut=generate("test",random.nextLong(),test,scenario,itemDifficulty);
        var devStudents=new HashSet<>(dev.stream().map(Sequence::student).toList());
        if(heldOut.stream().anyMatch(s->devStudents.contains(s.student())))throw new IllegalStateException("Student split overlap");
        var devTargets=targets(dev);var testTargets=targets(heldOut);
        var calibration=countStates(devTargets);var testStates=countStates(testTargets);
        var matchedTargets=scenario.name().equals("matched")?devTargets:
                targets(generate("matched-cal",calibrationSeed,cal,SCENARIOS.getFirst(),itemDifficulty));
        var matchedCalibration=countStates(matchedTargets);
        double global=new Count(devTargets.size(),(int)devTargets.stream().filter(Target::correct).count()).smoothed();
        double matchedGlobal=new Count(matchedTargets.size(),(int)matchedTargets.stream().filter(Target::correct).count()).smoothed();
        var ruleProbs=new LinkedHashMap<String,Double>();
        var matchedProbs=new LinkedHashMap<String,Double>();
        for(String state:STATES){var n=calibration.get(state);ruleProbs.put(state,n.n()>0?n.smoothed():global);
            var m=matchedCalibration.get(state);matchedProbs.put(state,m.n()>0?m.smoothed():matchedGlobal);}
        var all=new LinkedHashMap<String,List<Observation>>();METHODS.forEach(key->all.put(key,new ArrayList<>()));
        // All models predict the identical held-out target; test labels used only to score.
        for(var row:testTargets){
            var p=row.prediction();
            var probabilities=Map.of(BKT,p.bkt(),POOL,p.pooled(),RULE,ruleProbs.get(p.state()),
                    FROZEN_RULE,matchedProbs.get(p.state()),GLOBAL,global,RECENT,p.recent());
            for(String method:METHODS)all.get(method).add(new Observation(row.student(),row.correct(),probabilities.get(method)));
        }
        var scores=new LinkedHashMap<String,Metric>();METHODS.forEach(method->scores.put(method,metrics(all.get(method))));
        var comparisons=new ArrayList<Comparison>();
        for(String method:List.of(RULE,FROZEN_RULE,POOL,RECENT,GLOBAL)){
            // The same resampling seed for both scores/comparators gives paired student draws.
            comparisons.add(new Comparison(method,paired(all.get(BKT),all.get(method),seed,false,bootstrap),
                    paired(all.get(BKT),all.get(method),seed,true,bootstrap)));
        }
        return new Run(scenario.name(),seed,cal,test,devTargets.size(),testTargets.size(),calibration,ruleProbs,
                matchedCalibration,matchedProbs,testStates,scores,comparisons);
    }

    private static double[][] items(long seed){
        var random=new SplittableRandom(seed);var d=new double[KPS][STEPS];double sum=0;
        for(int k=0;k<KPS;k++)for(int i=0;i<STEPS;i++){d[k][i]=random.nextDouble(-.2,.2);sum+=d[k][i];}
        double mean=sum/(KPS*STEPS);
        for(int k=0;k<KPS;k++)for(int i=0;i<STEPS;i++)d[k][i]=-(d[k][i]-mean);
        return d;
    }
    private static List<Sequence> generate(String prefix,long seed,int students,Scenario scene,double[][] difficulty){
        var root=new SplittableRandom(seed);
        // Independent streams for heterogeneity, initial state, transition, forgetting, order, hints and response.
        var hetero=root.split();var initial=root.split();var learning=root.split();var forgetting=root.split();
        var order=root.split();var hints=root.split();var outcomes=root.split();
        var sequences=new ArrayList<Sequence>();
        for(int s=0;s<students;s++){
            double jitter=scene.heterogeneity()==0?0:scene.heterogeneity()*gaussian(hetero);
            for(int k=0;k<KPS;k++){
                boolean mastered=initial.nextDouble()<clip(L0+jitter,.01,.99);
                int[] positions={0,1,2,3,4,5,6,7};
                for(int i=STEPS-1;i>0;i--){int j=order.nextInt(i+1),x=positions[i];positions[i]=positions[j];positions[j]=x;}
                var attempts=new ArrayList<Attempt>();
                for(int i=0;i<STEPS;i++){
                    boolean hinted=hints.nextDouble()<HINT_RATE;
                    double d=scene.difficulty()*difficulty[k][positions[i]];
                    double g=clip((hinted?GH:GU)+d,.01,.95);
                    double slip=clip((hinted?SH:SU)-d,.01,.95);
                    boolean correct=outcomes.nextDouble()<(mastered?1-slip:g);
                    attempts.add(new Attempt(correct,hinted));
                    mastered=mastered?forgetting.nextDouble()>=scene.forgetting():learning.nextDouble()<T;
                }
                sequences.add(new Sequence(prefix+":"+s,"kp"+k,List.copyOf(attempts)));
            }
        }
        return sequences;
    }
    private static double gaussian(SplittableRandom r){
        double u=1-r.nextDouble(),v=r.nextDouble();
        return StrictMath.sqrt(-2*StrictMath.log(u))*StrictMath.cos(2*StrictMath.PI*v);
    }
    private static double clip(double value,double low,double high){return Math.min(high,Math.max(low,value));}

    private static List<Target> targets(List<Sequence> sequences){
        var result=new ArrayList<Target>();
        for(var seq:sequences)for(int t=1;t<seq.attempts().size();t++){
            Forecast p=forecast(seq,t); // history only; next hint, answer and hidden state not used
            result.add(new Target(seq.student(),seq.attempts().get(t).correct(),p));
        }
        return result;
    }
    private static Forecast forecast(Sequence seq,int before){
        if(before<1||before>=seq.attempts().size())throw new IllegalArgumentException("invalid history cutoff");
        var history=new ArrayList<BktObservation>();var evidence=new ArrayList<Evidence>();int correct=0;
        for(int i=0;i<before;i++){
            var a=seq.attempts().get(i);String id="synthetic-task-"+i;Instant at=Instant.EPOCH.plusSeconds(i);
            history.add(new BktObservation(id,seq.student(),seq.kp(),a.correct(),a.hinted(),at));
            if(a.correct())correct++;
        }
        // In synthetic research only, map earlier outcomes to proxy teacher evaluations at unique assignments.
        for(int i=before-1;i>=Math.max(0,before-3);i--){
            String id="synthetic-task-"+i;var a=seq.attempts().get(i);
            evidence.add(new Evidence(id,"submission-"+i,"feedback-"+i,id,id,
                    a.correct()?"meets_expectation":"needs_practice","synthetic proxy",Instant.EPOCH.plusSeconds(i)));
        }
        return new Forecast(BktCalculator.replay(history,FROZEN).nextCorrectProbability(),
                BktCalculator.replay(history,POOLED).nextCorrectProbability(),
                KnowledgeService.state(evidence,false),(correct+1.0)/(before+2.0));
    }
    private static Map<String,Count> countStates(List<Target> rows){
        var result=new LinkedHashMap<String,Count>();STATES.forEach(s->result.put(s,new Count(0,0)));
        for(var row:rows){String state=row.prediction().state();result.compute(state,(s,n)->n.add(row.correct()));}
        return result;
    }
    private static double loss(Observation o,boolean log){
        double p=o.probability();if(!(p>0&&p<1)||!Double.isFinite(p))throw new IllegalArgumentException("invalid probability");
        double y=o.correct()?1:0;return log?-(y*StrictMath.log(p)+(1-y)*StrictMath.log1p(-p)):(p-y)*(p-y);
    }
    private static Metric metrics(List<Observation> source){
        int n=source.size(),positives=0;double brier=0,log=0;
        int[] bins=new int[10],binYes=new int[10];double[] binProbability=new double[10];
        for(var o:source){
            if(o.correct())positives++;brier+=loss(o,false);log+=loss(o,true);
            int bin=Math.min(9,(int)(o.probability()*10));bins[bin]++;binProbability[bin]+=o.probability();
            if(o.correct())binYes[bin]++;
        }
        if(positives==0||positives==n)throw new IllegalArgumentException("AUC requires both classes");
        var sorted=new ArrayList<>(source);sorted.sort(Comparator.comparingDouble(Observation::probability));
        double posRanks=0;int i=0;
        while(i<n){
            int j=i+1;while(j<n&&Double.compare(sorted.get(j).probability(),sorted.get(i).probability())==0)j++;
            double averageRank=(i+1+j)*.5;
            for(int k=i;k<j;k++)if(sorted.get(k).correct())posRanks+=averageRank;
            i=j;
        }
        double auc=(posRanks-positives*(positives+1.0)/2)/(positives*(double)(n-positives));
        double ece=0;for(int bin=0;bin<10;bin++)if(bins[bin]>0)
            ece+=Math.abs(binYes[bin]-binProbability[bin])/n;
        return new Metric(n,positives,auc,brier/n,log/n,ece);
    }
    private static Interval paired(List<Observation> a,List<Observation> b,long seed,boolean log,int replicates){
        if(a.size()!=b.size())throw new IllegalArgumentException("paired size");
        Map<String,double[]> byStudent=new LinkedHashMap<>();
        for(int i=0;i<a.size();i++){
            var x=a.get(i);var y=b.get(i);if(!x.student().equals(y.student())||x.correct()!=y.correct())throw new IllegalArgumentException("pair mismatch");
            var s=byStudent.computeIfAbsent(x.student(),key->new double[2]);s[0]+=loss(x,log)-loss(y,log);s[1]++;
        }
        var sums=new ArrayList<>(byStudent.values());double total=0;for(var s:sums)total+=s[0];
        double[] values=new double[replicates];var r=new SplittableRandom(seed);
        for(int j=0;j<replicates;j++){
            double delta=0,count=0;
            for(int i=0;i<sums.size();i++){var s=sums.get(r.nextInt(sums.size()));delta+=s[0];count+=s[1];}
            values[j]=delta/count;
        }
        Arrays.sort(values);
        return new Interval(total/a.size(),values[(int)Math.floor(.025*(replicates-1))],
                values[(int)Math.ceil(.975*(replicates-1))],replicates);
    }
    private static Map<String,Object> aggregate(List<Run> runs){
        var output=new LinkedHashMap<String,Object>();
        for(var scenario:SCENARIOS){
            var group=runs.stream().filter(run->run.scenario().equals(scenario.name())).toList();
            var means=new LinkedHashMap<String,Object>();
            for(String method:METHODS){
                var scores=group.stream().map(run->run.metrics().get(method)).toList();
                var summary=new LinkedHashMap<String,Double>();
                summary.put("meanAuc",scores.stream().mapToDouble(Metric::auc).average().orElseThrow());
                summary.put("meanBrier",scores.stream().mapToDouble(Metric::brier).average().orElseThrow());
                summary.put("meanLogLoss",scores.stream().mapToDouble(Metric::logLoss).average().orElseThrow());
                summary.put("meanEce",scores.stream().mapToDouble(Metric::ece).average().orElseThrow());
                summary.put("minAuc",scores.stream().mapToDouble(Metric::auc).min().orElseThrow());
                summary.put("maxAuc",scores.stream().mapToDouble(Metric::auc).max().orElseThrow());
                means.put(method,summary);
            }
            output.put(scenario.name(),means);
        }
        return output;
    }
}
