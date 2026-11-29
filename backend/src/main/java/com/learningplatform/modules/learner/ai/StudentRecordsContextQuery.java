package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.analytics.service.KnowledgeService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Current knowledge-v2 projection; only the typed computed labels/recommendation reach the scene. */
@Component
final class StudentRecordsContextQuery {
    static final int MAX_COURSES=4,MAX_POINTS=6,MAX_INPUT_ROWS=256;
    record Snapshot(String version,List<String> materials){}
    private record Inputs(List<String> assignments,List<String> submissions,List<String> chapters,
                          List<String> points,List<String> resources,List<String> evidence){}
    private final JdbcTemplate jdbc;
    private final KnowledgeService knowledge;
    StudentRecordsContextQuery(JdbcTemplate jdbc,KnowledgeService knowledge){this.jdbc=jdbc;this.knowledge=knowledge;}

    Snapshot current(String owner,String offering,boolean lock){
        var selected=offerings(owner,offering);
        if(offering!=null&&selected.size()!=1)throw new GeneralAiScene.ContextChanged();
        if(lock){
            for(String id:selected){
                if(jdbc.queryForList("SELECT id FROM course_offerings WHERE id=? AND status='active' FOR SHARE",
                        String.class,id).isEmpty())throw new GeneralAiScene.ContextChanged();
                if(jdbc.queryForList("""
                        SELECT id FROM offering_members
                        WHERE offering_id=? AND user_id=? AND role='student' AND status='active' FOR SHARE
                        """,String.class,id,owner).isEmpty())throw new GeneralAiScene.ContextChanged();
            }
            if(!selected.equals(offerings(owner,offering)))throw new GeneralAiScene.ContextChanged();
        }
        var materials=new ArrayList<String>();
        var fingerprint=new StringBuilder();
        for(int i=0;i<selected.size();i++){
            String id=selected.get(i);
            var before=inputs(owner,id);
            if(lock){
                // Same domain order as save/submit and teacher review, before the account lock.
                // The assignment PK exclusive lock serializes first workspace save/submission;
                // published feedback takes the existing submission PK exclusive lock.
                lockRows("assignments",before.assignments(),true);
                lockRows("submissions",before.submissions(),false);
                lockRows("chapters",before.chapters(),false);
                lockRows("knowledge_points",before.points(),false);
                lockRows("resources",before.resources(),false);
                lockRows("knowledge_evidence",before.evidence(),false);
                if(!before.equals(inputs(owner,id)))throw new GeneralAiScene.ContextChanged();
            }
            fingerprint.append(id).append(':').append(before).append('|');
            var summary=knowledge.assistantSummary(owner,id);
            // No names or identifiers of courses, members, assignments, evidence or recommendation targets.
            materials.add(offering==null?"课程分组 "+(char)('A'+i)+"：":"当前课程：");
            for(var point:summary.points().stream().limit(MAX_POINTS).toList()){
                var title=GeneralAiText.safe(point.title(),200);
                if(!title.isBlank())materials.add("知识点："+title+"；平台状态："+state(point.state())+"；证据时效："+freshness(point.freshness()));
            }
            if(summary.points().isEmpty())materials.add("当前没有可见的知识点状态，不据此判断掌握。");
            var rec=summary.recommendation();
            if(rec!=null){
                var title=GeneralAiText.safe(rec.title(),200);
                if(!title.isBlank())materials.add("平台复习建议："+title+"；依据："+GeneralAiText.safe(rec.reason(),400));
            }
        }
        if(selected.isEmpty())materials.add("当前未找到本人可见的进行中课程知识点状态，请仅提供通用复习建议。");
        // Persist a conservative entitlement fingerprint in the existing internal policy version.
        // Archived (still readable) memberships remain in the entitlement set.
        String entitlement=offering==null?membershipFingerprint(owner,lock):"direct";
        if(lock&&!selected.equals(offerings(owner,offering)))throw new GeneralAiScene.ContextChanged();
        return new Snapshot("records-v2:"+entitlement+":"+digest(fingerprint.toString()).substring(0,20),List.copyOf(materials));
    }

    String membershipFingerprint(String owner,boolean lock){
        var ids=jdbc.queryForList("""
                SELECT offering_id FROM offering_members
                WHERE user_id=? AND role='student' AND status='active'
                ORDER BY offering_id LIMIT ?
                """+(lock?" FOR SHARE":""),String.class,owner,MAX_INPUT_ROWS+1);
        if(ids.size()>MAX_INPUT_ROWS)throw new GeneralAiScene.ContextChanged();
        return digest(String.join("|",ids));
    }

    private List<String> offerings(String owner,String offering){
        if(offering!=null)return jdbc.queryForList("""
                SELECT o.id FROM offering_members m JOIN course_offerings o ON o.id=m.offering_id
                WHERE m.user_id=? AND m.role='student' AND m.status='active' AND o.status='active' AND o.id=?
                """,String.class,owner,offering);
        return jdbc.queryForList("""
                SELECT o.id FROM offering_members m JOIN course_offerings o ON o.id=m.offering_id
                WHERE m.user_id=? AND m.role='student' AND m.status='active' AND o.status='active'
                ORDER BY o.id LIMIT ?
                """,String.class,owner,MAX_COURSES);
    }

    private Inputs inputs(String owner,String offering){
        return new Inputs(ids("assignments","offering_id=?",offering),
                ids("submissions","offering_id=? AND student_id=?",offering,owner),
                ids("chapters","offering_id=?",offering),ids("knowledge_points","offering_id=?",offering),
                ids("resources","offering_id=?",offering),
                ids("knowledge_evidence","offering_id=? AND student_id=? AND is_current=1",offering,owner));
    }
    // Table/condition strings are private constants at call sites, never provided by a client.
    private List<String> ids(String table,String where,Object... args){
        var rows=jdbc.queryForList("SELECT id FROM "+table+" WHERE "+where+" ORDER BY id LIMIT "+(MAX_INPUT_ROWS+1),String.class,args);
        if(rows.size()>MAX_INPUT_ROWS)throw new GeneralAiScene.ContextChanged();
        return rows;
    }
    private void lockRows(String table,List<String> ids,boolean exclusive){
        if(ids.isEmpty())return;
        var rows=jdbc.queryForList("SELECT id FROM "+table+" FORCE INDEX (PRIMARY) WHERE id IN ("+
                String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY id FOR "+(exclusive?"UPDATE":"SHARE"),
                String.class,ids.toArray());
        if(!ids.equals(rows))throw new GeneralAiScene.ContextChanged();
    }
    private static String state(String value){return switch(value){
        case "basically_mastered"->"基本掌握";
        case "needs_practice"->"需要练习";
        case "learning"->"学习中";
        case "insufficient_evidence"->"证据不足";
        default->throw new GeneralAiScene.ContextChanged();
    };}
    private static String freshness(String value){return switch(value){
        case "fresh"->"较新";
        case "stale"->"历史证据（超过九十天）";
        case "none"->"暂无";
        default->throw new GeneralAiScene.ContextChanged();
    };}
    private static String digest(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))).substring(0,32);}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
