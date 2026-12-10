package com.learningplatform.modules.analytics.dto;

import java.time.Instant;
import java.util.List;

/** 契约 1.12.0：学生本人学习行为（近 14 天逐日计数与最近行为明细）。 */
public final class MyActivityDTOs {
    private MyActivityDTOs() {}

    public record MyActivityDayDTO(String date, int chapterOpenedCount, int resourceOpenedCount,
            int editorOpenedCount, int previewOpenedCount, int workspaceSavedCount, int assignmentSubmittedCount,
            int helpRequestCreatedCount, int tutoringCompletedCount, int checkCompletedCount) {}

    public record MyActivityTotalsDTO(int chapterOpenedCount, int resourceOpenedCount, int editorOpenedCount,
            int previewOpenedCount, int workspaceSavedCount, int assignmentSubmittedCount,
            int helpRequestCreatedCount, int tutoringCompletedCount, int checkCompletedCount) {}

    /** 标题可空：对象可能已归档或删除，客户端据此只展示文案不展示链接。 */
    public record MyActivityEventDTO(String id, String type, String source, Instant receivedAt, String chapterId,
            String chapterTitle, String assignmentId, String assignmentTitle, String resourceId,
            String resourceTitle) {}

    public record MyActivityDTO(String offeringId, String from, String to, List<MyActivityDayDTO> days,
            MyActivityTotalsDTO totals, List<MyActivityEventDTO> recentEvents) {}
}
