package com.learningplatform.modules.learner.ai;

import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static com.learningplatform.modules.learner.ai.GeneralAiText.safe;

/**
 * Minimal homepage projection of the existing todo semantics. Never reads dashboard DTOs,
 * assignment descriptions, feedback, submissions' bodies, or workspace files.
 */
@Component
final class StudentHomeContextQuery {
    private static final int MAX_COURSES=6,MAX_TASKS=6;
    private static final DateTimeFormatter DEADLINE=DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.of("Asia/Shanghai"));
    private final JdbcTemplate jdbc;
    private final Clock clock;
    StudentHomeContextQuery(JdbcTemplate jdbc,Clock clock){this.jdbc=jdbc;this.clock=clock;}

    List<String> current(String owner,boolean lock){
        // Foreign-key identities are used only in predicates. Do not project them into the model input.
        String locking=lock?" FOR SHARE":"";
        var courses=jdbc.queryForList("""
                SELECT o.title
                FROM offering_members m JOIN course_offerings o ON o.id=m.offering_id
                WHERE m.user_id=? AND m.role='student' AND m.status='active' AND o.status='active'
                ORDER BY o.title,o.id LIMIT ?
                """+locking,String.class,owner,MAX_COURSES);
        var tasks=tasks(owner);
        if(lock){
            // Both submission and workspace save use the assignment shared lock before the workspace row.
            // Lock selected offerings/members first, then assignments exclusively in stable order.
            // Existing workspace edits do not change the existence-based task state.
            for(String offering:tasks.stream().map(t->(String)t.get("offering_id")).distinct().sorted().toList()){
                jdbc.queryForList("SELECT id FROM course_offerings WHERE id=? FOR SHARE",String.class,offering);
                jdbc.queryForList("SELECT id FROM offering_members WHERE offering_id=? AND user_id=? FOR SHARE",
                        String.class,offering,owner);
            }
            var ids=ids(tasks);
            for(String id:ids)jdbc.queryForList("SELECT id FROM assignments WHERE id=? FOR UPDATE",String.class,id);
            var confirmed=tasks(owner);
            if(!ids.equals(ids(confirmed)))throw new GeneralAiScene.ContextChanged();
            tasks=confirmed;
        }
        var text=new ArrayList<String>();
        for(var title:courses)text.add("进行中课程："+safe(title,200));
        var now=clock.instant();
        for(var task:tasks){
            var due=AiGeneralStore.instant(task.get("due_at"));
            var state="IN_PROGRESS".equals(task.get("task_state"))?"进行中":"未开始";
            text.add("待完成："+safe((String)task.get("title"),200)+"；课程："+safe((String)task.get("course_title"),200)
                    +"；截止："+DEADLINE.format(due)+"；状态："+state+(due.isBefore(now)?"（已过截止时间，请在页面确认是否仍可提交）":""));
        }
        if(courses.isEmpty())text.add("当前未找到可见的进行中课程。");
        if(tasks.isEmpty())text.add("当前未找到尚未提交的已发布待办任务。");
        return List.copyOf(text);
    }
    private static List<String> ids(List<Map<String,Object>> rows){
        return rows.stream().map(r->(String)r.get("assignment_id")).sorted().toList();
    }
    private List<Map<String,Object>> tasks(String owner){
        return jdbc.queryForList("""
                SELECT o.id AS offering_id,a.id AS assignment_id,o.title AS course_title,a.title,a.due_at,
                  CASE WHEN EXISTS(SELECT 1 FROM workspaces w
                    WHERE w.assignment_id=a.id AND w.student_id=m.user_id)
                  THEN 'IN_PROGRESS' ELSE 'NOT_STARTED' END AS task_state
                FROM offering_members m
                JOIN course_offerings o ON o.id=m.offering_id
                JOIN assignments a ON a.offering_id=o.id
                WHERE m.user_id=? AND m.role='student' AND m.status='active'
                  AND o.status='active' AND a.status='published'
                  AND NOT EXISTS(SELECT 1 FROM submissions s
                     WHERE s.assignment_id=a.id AND s.student_id=m.user_id AND s.is_current=1)
                ORDER BY a.due_at,a.id LIMIT ?
                """,owner,MAX_TASKS);
    }
}
