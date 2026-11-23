-- ============================================================================
-- V22：check_rule_snapshot —— 判题规则与主知识点的不可变快照
-- ============================================================================
-- 动机（已实证）：
--   1) assignment_checks.policy_snapshot 在 complete()/expire() 时被置 NULL
--      → 判题完成后无法得知"实际执行了哪些规则"
--   2) assignment_check_policies 每作业仅 1 行（assignment_id 为主键），
--      savePolicy 用 ON DUPLICATE KEY UPDATE；V20 已原地改写 config
--      → 事后 join 无法保证与实际执行一致
--   3) assignment_knowledge_points 可被迁移直接修改（V20 有先例）
--      → 事后读当前映射会导致历史判题归属错误
-- 写入点：CheckService.create 的事务内（store.enqueue 之后），与 check 行原子。
-- 只存规则，不含学生代码，与 file_snapshot 的保留策略无关。
-- 刻意不建外键：避免 12 处测试清理清单改动；归属由服务层保证。

CREATE TABLE check_rule_snapshot (
  assignment_check_id        CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  assignment_id              CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  student_id                 CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  workspace_revision         INT          NOT NULL,
  policy_version             INT          NOT NULL,
  checker_version            VARCHAR(64)  NOT NULL,
  primary_knowledge_point_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  rules_json                 JSON         NOT NULL,
  rule_set_hash              CHAR(64)     NOT NULL,
  total_rules                INT          NOT NULL,
  created_at                 DATETIME(6)  NOT NULL,

  PRIMARY KEY (assignment_check_id),
  KEY ix_check_rule_snapshot_assignment (assignment_id),

  CONSTRAINT ck_check_rule_snapshot_revision CHECK (workspace_revision > 0),
  CONSTRAINT ck_check_rule_snapshot_policy   CHECK (policy_version >= 0),
  CONSTRAINT ck_check_rule_snapshot_rules    CHECK (total_rules > 0)
) ENGINE=InnoDB DEFAULT CHARACTER SET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- rule_set_hash 的定义（规范化序列化、规则数组定序、六条固定向量）
--   见 docs/features 阶段的《阶段1a-规则哈希规范》；本注释不复述。
--   checker_version 取自 assignment_checks.checker_version（不在此重复硬编码）。
