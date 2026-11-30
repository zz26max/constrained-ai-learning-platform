package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.analytics.service.KnowledgeService;
import com.learningplatform.modules.analytics.service.OfferingAnalyticsService;
import com.learningplatform.modules.auth.mapper.UserMapper;
import com.learningplatform.modules.courses.service.CourseAccess;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static com.learningplatform.modules.learner.ai.AiSnapshotLocks.digest;

/** Typed, privacy-suppressed projection of the existing teacher aggregates. */
@Component
final class TeacherAnalyticsContextQuery {
    private static final int MAX_ROWS=512,MAX_POINTS=6,MAX_ISSUES=3;
    private static final String EMPTY="本次没有满足外发条件的班级聚合摘要，请仅提供通用教学指导。";
    record Snapshot(String version,List<String> materials,List<String> localMaterials){}
    private record Inputs(List<String> assignments,List<String> submissions,List<String> chapters,
                          List<String> points,List<String> evidence,List<String> feedback,List<String> published){}
    private final JdbcTemplate jdbc;
    private final OfferingAnalyticsService analytics;
    private final KnowledgeService knowledge;
    private final UserMapper users;
    TeacherAnalyticsContextQuery(JdbcTemplate jdbc,OfferingAnalyticsService analytics,KnowledgeService knowledge,UserMapper users){
        this.jdbc=jdbc;this.analytics=analytics;this.knowledge=knowledge;this.users=users;
    }

    Snapshot current(String owner,String offering,boolean lock){
        var cohort=cohort(offering,lock);
        String entitlement=digest(String.join("|",cohort));
        // A complete two-cell partition and issue complement must both meet k; no analytics for smaller cohorts.
        if(cohort.size()<2*TeacherAnalyticsPrivacy.K)
            return new Snapshot(version(entitlement,"suppressed"),List.of(EMPTY),List.of(EMPTY));
        var before=inputs(offering);
        if(lock){
            // Same source lock order as student records and existing workspace/submission/review writes.
            AiSnapshotLocks.lockRows(jdbc,"assignments",before.assignments(),true);
            AiSnapshotLocks.lockRows(jdbc,"submissions",before.submissions(),false);
            AiSnapshotLocks.lockRows(jdbc,"chapters",before.chapters(),false);
            AiSnapshotLocks.lockRows(jdbc,"knowledge_points",before.points(),false);
            AiSnapshotLocks.lockRows(jdbc,"knowledge_evidence",before.evidence(),false);
            AiSnapshotLocks.lockRows(jdbc,"feedback",before.feedback(),false);
            if(!before.equals(inputs(offering)))throw new GeneralAiScene.ContextChanged();
        }
        var user=users.findActiveIdentityById(owner).orElseThrow(CourseAccess::notFound);
        var mastery=analytics.mastery(offering,user);
        if(mastery.studentCount()!=cohort.size())throw new GeneralAiScene.ContextChanged();
        var materials=new ArrayList<String>();
        var localMaterials=new ArrayList<String>();
        for(var p:mastery.items()){
            if(materials.size()>=MAX_POINTS)break;
            if(p.studentCount()!=cohort.size())throw new GeneralAiScene.ContextChanged();
            var bands=TeacherAnalyticsPrivacy.distribution(p.distribution(),cohort.size());
            if(!bands.isEmpty()){
                String alias=TeacherAnalyticsPrivacy.pointAlias(materials.size());
                String topic=TeacherAnalyticsPrivacy.controlledTopic(p.title());
                String distribution="；安全状态分布："+String.join("，",bands);
                materials.add(alias+(topic.isBlank()?"":"（"+topic+"）")+distribution);
                // Local-only label for the authorized teacher; never in the outbound Context.
                String localTitle=GeneralAiText.safe(p.title(),200).replaceAll("[\\r\\n]"," ").strip();
                localMaterials.add(alias+(localTitle.isBlank()?"":"（"+localTitle+"）")+distribution);
            }
        }
        var confirmed=knowledge.assistantConfirmedIssues(offering,before.published(),Set.copyOf(cohort));
        confirmed.stream().map(i->TeacherAnalyticsPrivacy.issue(i.tag(),i.confirmedStudents(),cohort.size()))
                .filter(java.util.Objects::nonNull).limit(MAX_ISSUES).forEach(title->{
                    String issue="已确认共性复习方向："+title;
                    materials.add(issue);localMaterials.add(issue);
                });
        if(!cohort.equals(cohort(offering,lock))||!before.equals(inputs(offering)))throw new GeneralAiScene.ContextChanged();
        if(materials.isEmpty()){materials.add(EMPTY);localMaterials.add(EMPTY);}
        return new Snapshot(version(entitlement,before.toString()),List.copyOf(materials),List.copyOf(localMaterials));
    }

    String cohortFingerprint(String offering,boolean lock){return digest(String.join("|",cohort(offering,lock)));}
    private List<String> cohort(String offering,boolean lock){
        var rows=jdbc.queryForList("""
                SELECT user_id FROM offering_members
                WHERE offering_id=? AND role='student' AND status='active'
                ORDER BY user_id LIMIT ?
                """+(lock?" FOR SHARE":""),String.class,offering,MAX_ROWS+1);
        if(rows.size()>MAX_ROWS)throw new GeneralAiScene.ContextChanged();
        return rows;
    }
    private Inputs inputs(String offering){
        return new Inputs(ids("assignments","offering_id=?",offering),ids("submissions","offering_id=?",offering),
                ids("chapters","offering_id=?",offering),ids("knowledge_points","offering_id=?",offering),
                ids("knowledge_evidence","offering_id=? AND is_current=1",offering),ids("feedback","offering_id=?",offering),
                ids("assignments","offering_id=? AND status='published'",offering));
    }
    private List<String> ids(String table,String where,Object... args){return AiSnapshotLocks.ids(jdbc,table,where,MAX_ROWS,args);}
    private static String version(String entitlement,String input){return "teach-v1:"+entitlement+":"+digest(input).substring(0,20);}
}
