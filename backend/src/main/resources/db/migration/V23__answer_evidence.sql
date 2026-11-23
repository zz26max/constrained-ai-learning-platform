-- ============================================================================
-- V23：answer_evidence（自动判题证据） + evidence_task_failure（后台任务失败状态）
-- ============================================================================
-- 为什么不复用 knowledge_evidence（V13，全库未被 ALTER 过）：
--   feedback_id NOT NULL + fk_ke_feedback(feedback_id,submission_id) → 判题无教师评价
--   ck_ke_result 三值是教师语义 → 判题是二元对错
--   uq_current_knowledge_evidence 每"学生×作业×知识点"仅 1 条当前证据 → 与教师证据冲突
--   submission_id NOT NULL → 判题可发生在未提交的 revision 上
-- 结论：放宽任一约束都会破坏 knowledge-v2 语义与 6 处测试断言 → 新建独立表。
--
-- 字段长度核对（`not_applicable` = 14 字符）：
--   outcome VARCHAR(16) / independence VARCHAR(16) / independence_basis VARCHAR(48)
--   evidence_quality VARCHAR(32) / error_class VARCHAR(32) / checker_version VARCHAR(64)
--   rule_set_hash CHAR(64)

CREATE TABLE answer_evidence (
  id                   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  student_id           CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  offering_id          CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  assignment_id        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  knowledge_point_id   CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,

  -- 溯源：该判题 revision 对应的提交（由 assignment+student+workspace_revision 唯一确定）
  -- 可空：判题可先于提交；对账时可由 NULL 补为该 revision 的提交
  submission_id        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  assignment_check_id  CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  workspace_revision   INT      NOT NULL,

  -- 自包含的判题事实（不依赖可变的 policy 行）
  policy_version       INT         NOT NULL,
  checker_version      VARCHAR(64) NOT NULL,
  rule_set_hash        CHAR(64)    NOT NULL,
  total_rules          INT         NOT NULL,
  failed_rules         INT         NOT NULL,
  failed_rule_ids      JSON        NOT NULL,
  outcome              VARCHAR(16) NOT NULL,
  error_class          VARCHAR(32) NULL,

  -- 独立性（四值）与派生质量
  independence          VARCHAR(16) NOT NULL,
  initial_independence  VARCHAR(16) NULL,
  independence_basis    VARCHAR(48) NOT NULL,
  independence_resolved TINYINT     NOT NULL,
  resolved_at           DATETIME(6) NULL,
  hint_level            INT         NULL,

  evidence_quality      VARCHAR(32) NOT NULL,
  is_current            TINYINT     NOT NULL,
  current_slot          TINYINT GENERATED ALWAYS AS (CASE WHEN is_current=1 THEN 1 ELSE NULL END) STORED,
  occurred_at           DATETIME(6) NOT NULL,

  PRIMARY KEY (id),
  UNIQUE KEY uq_answer_evidence_source  (assignment_check_id, knowledge_point_id),
  UNIQUE KEY uq_answer_evidence_current (student_id, assignment_id, knowledge_point_id, current_slot),
  KEY ix_answer_evidence_read           (student_id, offering_id, knowledge_point_id, is_current, occurred_at, id),
  KEY ix_answer_evidence_student_time   (student_id, occurred_at),
  KEY ix_answer_evidence_unresolved     (independence_resolved, occurred_at),

  CONSTRAINT ck_answer_evidence_outcome     CHECK (outcome IN ('correct','wrong','not_applicable')),
  CONSTRAINT ck_answer_evidence_independence CHECK (independence IN ('unassisted','hinted','assisted','unknown')),
  CONSTRAINT ck_answer_evidence_current     CHECK (is_current IN (0,1)),
  CONSTRAINT ck_answer_evidence_counts      CHECK (total_rules > 0 AND failed_rules >= 0 AND failed_rules <= total_rules),
  CONSTRAINT ck_answer_evidence_revision    CHECK (workspace_revision > 0),
  CONSTRAINT ck_answer_evidence_policy      CHECK (policy_version >= 0),
  CONSTRAINT ck_answer_evidence_hint        CHECK (hint_level IS NULL OR hint_level BETWEEN 0 AND 3),
  CONSTRAINT ck_answer_evidence_resolved    CHECK (independence_resolved IN (0,1)),

  -- 「未定必然 unknown」：防止写出"临时但 positive"的矛盾状态
  CONSTRAINT ck_answer_evidence_provisional
    CHECK (independence_resolved = 1 OR independence = 'unknown'),

  -- 派生字段一致性：未受助必然 0 提示；有提示必然 >=1
  -- 用 COALESCE 是因为 MySQL 中 NULL = 0 求值为 UNKNOWN，CHECK 会放行
  CONSTRAINT ck_answer_evidence_unassisted_no_hint
    CHECK (independence <> 'unassisted' OR COALESCE(hint_level,-1) = 0),
  CONSTRAINT ck_answer_evidence_hinted_has_hint
    CHECK (independence <> 'hinted' OR COALESCE(hint_level,0) >= 1)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 不建外键（刻意）：可空 submission_id + 避免 12 处测试清理清单改动。
-- 归属由服务层强校验：offering / knowledge_point / assignment / student 必须一致。


-- ----------------------------------------------------------------------------
-- evidence_task_failure：补偿与对账的失败状态
-- ----------------------------------------------------------------------------
-- 为什么独立成表，而不是给 check_rule_snapshot / answer_evidence 加列：
--   1) check_rule_snapshot 是**不可变快照**，加可变列会破坏其语义
--   2) 证据写入失败时 answer_evidence 行**根本不存在**，无处挂状态
--   3) 失败状态纯属运维数据，可整体 TRUNCATE，与业务事实解耦
-- 刻意不建外键：task_key 是复合字符串（'write:<checkId>' / 'resolve:<evidenceId>'）。

CREATE TABLE evidence_task_failure (
  task_key        VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  task_kind       VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  attempts        INT          NOT NULL DEFAULT 0,
  last_error_at   DATETIME(6)  NULL,
  next_attempt_at DATETIME(6)  NOT NULL,
  last_error_code VARCHAR(64)  NULL,
  quarantined     TINYINT      NOT NULL DEFAULT 0,
  created_at      DATETIME(6)  NOT NULL,
  updated_at      DATETIME(6)  NOT NULL,

  PRIMARY KEY (task_key),
  KEY ix_evidence_task_due (quarantined, next_attempt_at),

  CONSTRAINT ck_evidence_task_kind
    CHECK (task_kind IN ('write','resolve')),
  CONSTRAINT ck_evidence_task_attempts
    CHECK (attempts >= 0),
  CONSTRAINT ck_evidence_task_quarantined
    CHECK (quarantined IN (0,1))
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 退避：第 n 次失败后 delay = min(2^(n-1) 分钟, 60 分钟)
-- 隔离：attempts >= ANALYTICS_EVIDENCE_MAX_ATTEMPTS（默认 8）→ quarantined=1，移出主扫描
-- 不变量：失败状态只影响调度，不影响事实；记录与证据永不因失败被删除或改写
