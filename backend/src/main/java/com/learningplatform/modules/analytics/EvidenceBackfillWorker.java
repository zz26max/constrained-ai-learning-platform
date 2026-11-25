package com.learningplatform.modules.analytics;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 判题证据的两个后台职责（方案书 §6.3 / §6.7）。
 *
 * <ul>
 *   <li><b>职责 1 补偿</b>：判题已完成、快照存在、尚无证据 → 补写</li>
 *   <li><b>职责 2 对账</b>：证据已存在但独立性仍是临时态 → 补全</li>
 * </ul>
 *
 * <p>两者都：① 无年龄下限（长期停机后可排空）；② 排除已隔离与未到期的记录；
 * ③ 失败按指数退避推后，不占用批次头部。</p>
 *
 * <p>开关从属：主开关 {@code analytics.check-evidence-enabled=false} 时**一律不执行**，
 * 这样回滚只需关一个开关即可止血。</p>
 */
@Component
public class EvidenceBackfillWorker {

    private static final Logger LOG = LoggerFactory.getLogger(EvidenceBackfillWorker.class);

    private final AnswerEvidenceStore store;
    private final AnswerEvidenceService evidence;
    private final Clock clock;
    private final boolean enabled;
    private final boolean backfillEnabled;
    private final boolean reconcileEnabled;
    private final int batchSize;

    public EvidenceBackfillWorker(AnswerEvidenceStore store, AnswerEvidenceService evidence, Clock clock,
                                  @Value("${analytics.check-evidence-enabled:false}") boolean enabled,
                                  @Value("${analytics.evidence-backfill-enabled:false}") boolean backfillEnabled,
                                  @Value("${analytics.evidence-reconcile-enabled:false}") boolean reconcileEnabled,
                                  @Value("${analytics.evidence-batch-size:200}") int batchSize) {
        this.store = store;
        this.evidence = evidence;
        this.clock = clock;
        this.enabled = enabled;
        this.backfillEnabled = backfillEnabled;
        this.reconcileEnabled = reconcileEnabled;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${analytics.evidence-scan-ms:60000}")
    public void scan() {
        if (!enabled) {
            return;
        }
        if (backfillEnabled) {
            backfill();
        }
        if (reconcileEnabled) {
            reconcile();
        }
        // 快照缺失的判题永远补不出证据：只统计与告警，绝不重试、绝不补造快照。
        int missing = store.snapshotMissingCount();
        if (missing > 0) {
            LOG.warn("evidence_snapshot_missing_total count={} (quarantined, no auto-recovery)", missing);
        }
    }

    /** 快照缺失（永久不可恢复）的判题数，供运维查询。 */
    public int snapshotMissing() {
        return store.snapshotMissingCount();
    }

    /** 职责 1：补写缺失证据。 */
    public int backfill() {
        int processed = 0;
        try {
            for (String checkId : store.backfillCandidates(clock.instant(), batchSize)) {
                evidence.record(checkId);
                processed++;
            }
        } catch (RuntimeException failure) {
            LOG.warn("Evidence backfill scan failed ({})", failure.getClass().getSimpleName());
        }
        return processed;
    }

    /** 职责 2：对账临时态。 */
    public int reconcile() {
        int processed = 0;
        try {
            for (String evidenceId : store.reconcileCandidates(clock.instant(), batchSize)) {
                evidence.reconcile(evidenceId);
                processed++;
            }
        } catch (RuntimeException failure) {
            LOG.warn("Evidence reconcile scan failed ({})", failure.getClass().getSimpleName());
        }
        return processed;
    }

    /** 被隔离（永久失败）的任务数，供可观测性与运维使用。 */
    public int quarantined() {
        return store.quarantinedCount();
    }
}
