-- R9-C1: additive non-assignment storage. Legacy tutoring remains the sole assignment writer.
CREATE TABLE ai_conversations (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 owner_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 scene VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 scope_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 scope_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 offering_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 chapter_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 resource_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 feedback_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
 status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'active',
 next_message_sequence INT NOT NULL DEFAULT 1,
 created_at DATETIME(6) NOT NULL, updated_at DATETIME(6) NOT NULL,
 PRIMARY KEY(id), UNIQUE KEY uq_ai_conversation_scope(id,owner_user_id,scope_key),
 KEY ix_ai_conversation_owner_scope(owner_user_id,scope_key,updated_at),
 FOREIGN KEY(owner_user_id) REFERENCES users(id),
 FOREIGN KEY(offering_id) REFERENCES course_offerings(id),
 FOREIGN KEY(chapter_id,offering_id) REFERENCES chapters(id,offering_id),
 FOREIGN KEY(resource_id) REFERENCES resources(id),
 FOREIGN KEY(feedback_id) REFERENCES feedback(id),
 CHECK(status IN ('active','closed')), CHECK(next_message_sequence>0), CHECK(CHAR_LENGTH(scope_key)>0),
 CHECK(
   (scene='LEARNING_HOME' AND scope_type='studentHome' AND offering_id IS NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseOffering' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseChapter' AND offering_id IS NOT NULL AND chapter_id IS NOT NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='COURSE_LEARNING' AND scope_type='courseResource' AND offering_id IS NOT NULL AND chapter_id IS NOT NULL AND resource_id IS NOT NULL AND feedback_id IS NULL)
   OR (scene='ASSIGNMENT_REVIEW' AND scope_type='publishedReview' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NOT NULL)
   OR (scene='LEARNING_ANALYTICS' AND scope_type='studentRecords' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='LEARNING_ANALYTICS' AND scope_type='studentRecordsSummary' AND offering_id IS NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
   OR (scene='TEACHER_ANALYTICS' AND scope_type='teacherOfferingAnalytics' AND offering_id IS NOT NULL AND chapter_id IS NULL AND resource_id IS NULL AND feedback_id IS NULL)
 )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_requests (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 conversation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 owner_user_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 scope_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 action VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'queued',
 pending_slot TINYINT GENERATED ALWAYS AS (CASE WHEN status IN ('queued','running') THEN 1 ELSE NULL END) STORED,
 generation_policy_version VARCHAR(64) NULL, review_policy_version VARCHAR(64) NULL,
 error_code VARCHAR(40) NULL, provider_call_count INT NOT NULL DEFAULT 0,
 input_tokens INT NULL, output_tokens INT NULL,
 started_at DATETIME(6) NULL, completed_at DATETIME(6) NULL,
 content_expires_at DATETIME(6) NOT NULL, content_purged_at DATETIME(6) NULL,
 created_at DATETIME(6) NOT NULL, updated_at DATETIME(6) NOT NULL,
 PRIMARY KEY(id), UNIQUE KEY uq_ai_request_conversation(id,conversation_id),
 UNIQUE KEY uq_ai_pending(owner_user_id,scope_key,pending_slot),
 KEY ix_ai_user_budget(owner_user_id,created_at),
 KEY ix_ai_scope_budget(owner_user_id,scope_key,created_at),
 KEY ix_ai_queue(status,created_at), KEY ix_ai_expiry(content_expires_at),
 FOREIGN KEY(conversation_id,owner_user_id,scope_key) REFERENCES ai_conversations(id,owner_user_id,scope_key),
 CHECK(CHAR_LENGTH(action)>0), CHECK(status IN ('queued','running','completed','fallback','failed')),
 CHECK(provider_call_count BETWEEN 0 AND 2), CHECK(input_tokens IS NULL OR input_tokens>=0),
 CHECK(output_tokens IS NULL OR output_tokens>=0),
 CHECK((status IN ('queued','running') AND completed_at IS NULL) OR (status IN ('completed','fallback','failed') AND completed_at IS NOT NULL)),
 CHECK(status NOT IN ('completed','fallback') OR review_policy_version IS NOT NULL),
 CHECK(content_expires_at>=created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ai_messages (
 id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 conversation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 sequence INT NOT NULL, role VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 content TEXT NULL, citations JSON NULL, created_at DATETIME(6) NOT NULL, content_purged_at DATETIME(6) NULL,
 PRIMARY KEY(id), UNIQUE KEY uq_ai_message_sequence(conversation_id,sequence),
 UNIQUE KEY uq_ai_message_role(request_id,role),
 FOREIGN KEY(request_id,conversation_id) REFERENCES ai_requests(id,conversation_id),
 CHECK(sequence>0), CHECK(role IN ('user','assistant')),
 CHECK(content IS NULL OR content_purged_at IS NULL),
 CHECK(role='assistant' OR citations IS NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
