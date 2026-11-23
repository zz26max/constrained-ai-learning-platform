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
            // 快照缺失由分析侧以 evidence_missing_snapshot 指标暴露，不影响学生看到的判题结果。
            LOG.warn("Rule snapshot not recorded checkId={} type={}", checkId, failure.getClass().getSimpleName());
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
}
