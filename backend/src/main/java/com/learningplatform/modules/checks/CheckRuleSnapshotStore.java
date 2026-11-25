package com.learningplatform.modules.checks;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/**
 * 判题规则与主知识点的**不可变快照**。
 *
 * <p>写入点：{@code CheckService.create} 的事务内（{@code store.enqueue} 之后）。
 * 此刻 {@code job.policy()} 就是即将执行、并被写入 {@code assignment_checks.policy_snapshot}
 * 的同一份配置；{@code policy_snapshot} 会在 {@code complete()}/{@code expire()} 时被清空，
 * 而 {@code assignment_check_policies} 可被原地改写（V20 有先例）——因此必须在此刻落盘。</p>
 *
 * <p>同一时点还冻结 {@code primary_knowledge_point_id}，避免后续映射变更导致历史判题归属漂移。</p>
 */
@Component
public class CheckRuleSnapshotStore {

    private static final Logger LOG = LoggerFactory.getLogger(CheckRuleSnapshotStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final boolean enabled;

    public CheckRuleSnapshotStore(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                                  @Value("${analytics.check-evidence-enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.enabled = enabled;
    }

    /**
     * 记录快照。失败**不阻断判题**——快照是分析基础，判题是主功能。
     */
    public void record(String checkId, String assignmentId, String studentId, int revision,
                       CheckStore.Policy policy, String checkerVersion, String primaryKnowledgePointId) {
        if (!enabled || policy == null || policy.config() == null) {
            return;
        }
        try {
            int totalRules = totalRules(policy.config());
            if (totalRules <= 0) {
                return;
            }
            String rulesJson = json.writeValueAsString(policy.config());
            String hash = RuleSetHash.of(policy.config());
            if (hash == null) {
                return;
            }
            Instant now = clock.instant();
            jdbc.update("""
                    INSERT INTO check_rule_snapshot(assignment_check_id,assignment_id,student_id,workspace_revision,
                        policy_version,checker_version,primary_knowledge_point_id,rules_json,rule_set_hash,total_rules,created_at)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, checkId, assignmentId, studentId, revision, policy.version(), checkerVersion,
                    primaryKnowledgePointId, rulesJson, hash, totalRules,
                    LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        } catch (RuntimeException failure) {
            // B+D：快照写入失败不再静默吞掉。在同一事务内落一条 task_kind='snapshot' 的
            // 失败记录并永久隔离，使"判题成功但快照缺失"成为可查询、可统计的事实。
            // 若该标记也写不进去（连接已断等），markSnapshotMissing 会抛出，
            // 由 CheckService.create 的事务整体回滚，绝不留"有判题、无快照、无标记"的残缺。
            markSnapshotMissing(checkId, assignmentId, failure);
        }
    }

    private static int totalRules(Map<String, Object> config) {
        Object rules = config.get("rules");
        if (rules instanceof List<?> list) {
            return list.size();
        }
        // sql_text 只有一个隐式规则（结果集比对）
        return "sql_text".equals(config.get("kind")) ? 1 : 0;
    }

    /**
     * 记录"快照缺失"并永久隔离该判题任务。
     *
     * <p>与快照写入使用同一个 {@link JdbcTemplate}，因此处于调用方
     * （{@code CheckService.create} 的 {@code @Transactional}）**同一个事务**：
     * 判题行、失败标记要么一起提交，要么一起回滚。</p>
     *
     * <p>幂等：{@code task_key} 是主键，重复触发只更新既有行，不会产生多条。</p>
     *
     * <p>若本方法自身抛异常（例如连接已断），异常会向上冒泡，
     * 由外层事务回滚整个判题请求——这是刻意的"宁可不判题，也不留残缺"。</p>
     */
    private void markSnapshotMissing(String checkId, String assignmentId, RuntimeException failure) {
        java.time.Instant now = clock.instant();
        String key = "snapshot:" + checkId;
        String code = failure.getClass().getSimpleName();
        try {
            jdbc.update("""
                    INSERT INTO evidence_task_failure(task_key,task_kind,attempts,last_error_at,next_attempt_at,
                        last_error_code,quarantined,created_at,updated_at)
                    VALUES(?, 'snapshot', 1, ?, ?, ?, 1, ?, ?)
                    ON DUPLICATE KEY UPDATE
                        last_error_at=VALUES(last_error_at),
                        last_error_code=VALUES(last_error_code),
                        quarantined=1,
                        updated_at=VALUES(updated_at)
                    """, key, LocalDateTime.ofInstant(now, ZoneOffset.UTC), LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                    code, LocalDateTime.ofInstant(now, ZoneOffset.UTC), LocalDateTime.ofInstant(now, ZoneOffset.UTC));
            LOG.error("evidence_snapshot_missing checkId={} assignmentId={} error={} quarantined=true",
                    checkId, assignmentId, code);
        } catch (RuntimeException markerFailure) {
            failure.addSuppressed(markerFailure);
            throw new IllegalStateException(
                    "快照与失败标记均无法写入，拒绝提交判题任务 checkId=" + checkId, failure);
        }
    }
}
