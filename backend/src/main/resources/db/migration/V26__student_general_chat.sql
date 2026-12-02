ALTER TABLE ai_conversations
 DROP CHECK ai_conversations_chk_4,
 ADD CONSTRAINT chk_ai_conversation_scope CHECK(
   (scene='STUDENT_CHAT' AND scope_type='studentChat' AND scope_key='STUDENT_CHAT' AND offering_id IS NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='LEARNING_HOME' AND scope_type='studentHome' AND offering_id IS NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseOffering' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseChapter' AND offering_id IS NOT NULL AND chapter_id IS NOT NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseResource' AND offering_id IS NOT NULL AND chapter_id IS NOT NULL AND resource_id IS NOT NULL AND feedback_id IS NULL)
   OR (scene='ASSIGNMENT_REVIEW' AND scope_type='publishedReview' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NOT NULL)
   OR (scene='LEARNING_ANALYTICS' AND scope_type='studentRecords' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='LEARNING_ANALYTICS' AND scope_type='studentRecordsSummary' AND offering_id IS NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='TEACHER_ANALYTICS' AND scope_type='teacherOfferingAnalytics' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
 );
