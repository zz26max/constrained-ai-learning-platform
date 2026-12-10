package com.learningplatform.modules.analytics.mapper;

import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface MyActivityMapper {
    record MyEvent(String type, Instant receivedAt) {}

    record MyEventRow(String id, String type, String source, Instant receivedAt, String chapterId, String chapterTitle,
            String assignmentId, String assignmentTitle, String resourceId, String resourceTitle) {}

    List<MyEvent> myEvents(@Param("offeringId") String offeringId, @Param("userId") String userId,
            @Param("from") Instant from, @Param("to") Instant to);

    List<MyEventRow> recentEvents(@Param("offeringId") String offeringId, @Param("userId") String userId,
            @Param("limit") int limit);
}
