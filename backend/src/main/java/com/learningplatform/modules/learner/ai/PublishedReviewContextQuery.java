package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.courses.service.CourseAccess;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Published-feedback projection, deliberately not the student feedback/submission DTO. */
@Component
final class PublishedReviewContextQuery {
    record Target(String offeringId,String submissionId){}
    record Snapshot(int version,List<String> materials){}
    private final JdbcTemplate jdbc;
    PublishedReviewContextQuery(JdbcTemplate jdbc){this.jdbc=jdbc;}

    Target target(String owner,String feedback,boolean lock){
        var rows=jdbc.query("""
                SELECT offering_id,submission_id FROM feedback
                WHERE id=? AND student_id=? AND status='published'
                """+(lock?" FOR SHARE":""),(rs,n)->new Target(rs.getString("offering_id"),rs.getString("submission_id")),feedback,owner);
        if(rows.size()!=1)throw CourseAccess.notFound();
        return rows.getFirst();
    }

    void lockTarget(String owner,String feedback,Target probe){
        // Match the published-feedback write order: submission first, then feedback.
        if(jdbc.queryForList("SELECT id FROM submissions WHERE id=? FOR SHARE",String.class,probe.submissionId()).isEmpty())
            throw CourseAccess.notFound();
        if(!probe.equals(target(owner,feedback,true)))throw CourseAccess.notFound();
    }

    Snapshot current(String owner,String feedback,boolean lock){
        var rows=jdbc.queryForList("""
                SELECT base_version,overall_comment FROM feedback
                WHERE id=? AND student_id=? AND status='published'
                """+(lock?" FOR SHARE":""),feedback,owner);
        if(rows.size()!=1)throw CourseAccess.notFound();
        var row=rows.getFirst();
        var materials=new ArrayList<String>();
        var general=PublishedReviewText.safe((String)row.get("overall_comment"),1200);
        if(!general.isBlank())materials.add("教师总体反馈："+general);
        // Only titles from the immutable rubric snapshot and published text feedback.
        // No score/max_score, assignment requirement, submission/body or identity columns.
        for(var criterion:jdbc.queryForList("""
                SELECT s.title,r.comment
                FROM feedback f JOIN feedback_rubric_scores r ON r.feedback_id=f.id
                JOIN submission_rubric_snapshot s ON s.submission_id=f.submission_id AND s.criterion_id=r.criterion_id
                WHERE f.id=? AND f.student_id=? AND f.status='published'
                ORDER BY s.criterion_id LIMIT 6
                """+(lock?" FOR SHARE":""),feedback,owner)){
            var title=PublishedReviewText.safe((String)criterion.get("title"),200);
            var comment=PublishedReviewText.safe((String)criterion.get("comment"),600);
            if(!title.isBlank()&&!comment.isBlank())materials.add("维度："+title+"；教师反馈："+comment);
            else if(!title.isBlank())materials.add("维度："+title);
            else if(!comment.isBlank())materials.add("维度反馈："+comment);
        }
        if(materials.isEmpty())materials.add("当前无可用于复盘的文字反馈，请提供通用复习建议。");
        return new Snapshot(((Number)row.get("base_version")).intValue(),List.copyOf(materials));
    }
}
