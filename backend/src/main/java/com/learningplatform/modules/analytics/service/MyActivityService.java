package com.learningplatform.modules.analytics.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.learningplatform.modules.analytics.dto.MyActivityDTOs.*;
import com.learningplatform.modules.analytics.mapper.MyActivityMapper;
import com.learningplatform.modules.analytics.mapper.MyActivityMapper.MyEvent;
import com.learningplatform.modules.analytics.mapper.MyActivityMapper.MyEventRow;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.courses.service.AssignmentInput;
import com.learningplatform.modules.courses.service.CourseAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 学生本人学习行为：只汇总本人 {@code learning_events} 已有事实，与教师活动看板同为
 * 近 14 个 Asia/Shanghai 自然日、按 received_at 分日、无事件日期补零；不推断能力、扣分或成绩。
 *
 * <p>与教师看板的口径差异：多计 {@code check_completed}（本人判题事实），
 * 不计 {@code feedback_published}（该事件挂在学生名下，但动作是教师发布评价）。</p>
 */
@Service
public class MyActivityService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int WINDOW_DAYS = 14;
    private static final int MAX_LIMIT = 50;
    private final MyActivityMapper mapper;
    private final CourseAccess access;
    private final Clock clock;

    public MyActivityService(MyActivityMapper mapper, CourseAccess access, Clock clock) {
        this.mapper = mapper;
        this.access = access;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public MyActivityDTO activity(UserDTO user, String offeringId, int limit) {
        CourseAccess.role(user, "student");
        access.requireStudent(user, offeringId, false);
        if (limit < 1 || limit > MAX_LIMIT) throw AssignmentInput.invalid();
        LocalDate to = LocalDate.ofInstant(clock.instant(), ZONE);
        LocalDate from = to.minusDays(WINDOW_DAYS - 1);
        Instant start = from.atStartOfDay(ZONE).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZONE).toInstant();
        Map<LocalDate, Day> days = new LinkedHashMap<>();
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) days.put(date, new Day(date));
        for (MyEvent event : mapper.myEvents(offeringId, user.id(), start, end)) {
            Day day = days.get(LocalDate.ofInstant(event.receivedAt(), ZONE));
            if (day != null) day.count(event.type());
        }
        List<MyActivityDayDTO> result = new ArrayList<>();
        int chapter = 0, resource = 0, editor = 0, preview = 0, saved = 0, submitted = 0, help = 0, tutoring = 0,
                check = 0;
        for (Day day : days.values()) {
            result.add(day.dto());
            chapter += day.chapter;
            resource += day.resource;
            editor += day.editor;
            preview += day.preview;
            saved += day.saved;
            submitted += day.submitted;
            help += day.help;
            tutoring += day.tutoring;
            check += day.check;
        }
        List<MyActivityEventDTO> recent = mapper.recentEvents(offeringId, user.id(), limit).stream()
                .map(MyActivityService::event).toList();
        return new MyActivityDTO(offeringId, from.toString(), to.toString(), result,
                new MyActivityTotalsDTO(chapter, resource, editor, preview, saved, submitted, help, tutoring, check),
                recent);
    }

    private static MyActivityEventDTO event(MyEventRow row) {
        return new MyActivityEventDTO(row.id(), row.type(), row.source(), row.receivedAt(), row.chapterId(),
                row.chapterTitle(), row.assignmentId(), row.assignmentTitle(), row.resourceId(), row.resourceTitle());
    }

    private static final class Day {
        private final LocalDate date;
        private int chapter, resource, editor, preview, saved, submitted, help, tutoring, check;

        private Day(LocalDate date) {
            this.date = date;
        }

        private void count(String type) {
            switch (type) {
                case "chapter_opened" -> chapter++;
                case "resource_opened" -> resource++;
                case "editor_opened" -> editor++;
                case "preview_opened" -> preview++;
                case "workspace_saved" -> saved++;
                case "assignment_submitted" -> submitted++;
                case "help_request_created" -> help++;
                case "tutoring_completed" -> tutoring++;
                case "check_completed" -> check++;
                default -> { }
            }
        }

        private MyActivityDayDTO dto() {
            return new MyActivityDayDTO(date.toString(), chapter, resource, editor, preview, saved, submitted, help,
                    tutoring, check);
        }
    }
}
