-- ============================================================================
-- V24：evidence_task_failure 支持 'snapshot' 类型
-- ============================================================================
-- 背景（T5-C0 定位、T5-C2 修复）：
--   CheckRuleSnapshotStore.record 原先 catch 掉所有 RuntimeException 只打 WARN。
--   一旦快照写入失败，判题行照常提交，但 check_rule_snapshot 无行 —— 且没有任何
--   持久化痕迹。进程重启后无法发现，补偿任务因"无快照"直接跳过，学习证据永久缺失。
--
-- 方案（B+D 组合）：
--   快照写入失败时，在**同一个事务内**写一条 task_kind='snapshot' 的失败记录并
--   quarantined=1（永久隔离，不自动重试）。若该标记也写不进去，则向上抛出，
--   由 CheckService.create 的事务整体回滚，绝不留下"有判题、无快照、无标记"的残缺状态。
--
-- 本次只扩展 CHECK 的允许值，不改变现有 write / resolve 的写入行为。

ALTER TABLE evidence_task_failure
    DROP CHECK ck_evidence_task_kind;

ALTER TABLE evidence_task_failure
    ADD CONSTRAINT ck_evidence_task_kind
    CHECK (task_kind IN ('write','resolve','snapshot'));

-- task_key 形如 'snapshot:<36 字符 UUID>' = 45 字符，VARCHAR(96) 足够，无需改列。
-- 不新增索引：既有 ix_evidence_task_due(quarantined, next_attempt_at) 已覆盖扫描；
-- snapshot 记录只做计数查询，数据量等于"快照写入失败的判题数"，预期极小。
--
-- ============================================================================
-- 回滚方案（Flyway 前向迁移约定，不提供 down 脚本）
-- ============================================================================
-- 若需回退到 V23 的约束，按顺序执行：
--   1) DELETE FROM evidence_task_failure WHERE task_kind = 'snapshot';
--   2) ALTER TABLE evidence_task_failure DROP CHECK ck_evidence_task_kind;
--   3) ALTER TABLE evidence_task_failure
--        ADD CONSTRAINT ck_evidence_task_kind CHECK (task_kind IN ('write','resolve'));
--   4) 回退代码（CheckRuleSnapshotStore 恢复 catch + WARN）
-- 注意：必须先删除 snapshot 行再收紧约束，否则 ALTER 会因存量数据违反新约束而失败。
-- 回退会**失去**"快照缺失"的追踪能力，属有损回退，仅在紧急情况下使用。
-- ============================================================================
