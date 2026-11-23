-- ============================================================================
-- V21：assignment_knowledge_points.is_primary + 试点回填
-- ============================================================================
-- 目的：让"每个作业至多一个主知识点"成为可查询的事实，供判题证据归属使用。
-- 可空：既有映射行不受影响；NULL 表示"未指定主知识点"（该作业不产证据）。
-- 唯一性（每作业至多一个 1）由服务层保证：MySQL 8 无法对可空列做部分唯一索引。

ALTER TABLE assignment_knowledge_points
    ADD COLUMN is_primary TINYINT NULL
        COMMENT '1=该作业的主知识点；NULL/0=非主；每作业至多一个 1';

-- 试点回填：…610（Web 静态检查）与 …612（HTML 迁移练习）均以「文档结构」为主
UPDATE assignment_knowledge_points
SET is_primary = 1
WHERE knowledge_point_id = '00000000-0000-4000-8000-000000000510'
  AND assignment_id IN ('00000000-0000-4000-8000-000000000610',
                        '00000000-0000-4000-8000-000000000612');

-- 同作业其余映射显式标 0，避免"全为 NULL"的歧义
UPDATE assignment_knowledge_points
SET is_primary = 0
WHERE assignment_id = '00000000-0000-4000-8000-000000000610'
  AND knowledge_point_id = '00000000-0000-4000-8000-000000000511';
