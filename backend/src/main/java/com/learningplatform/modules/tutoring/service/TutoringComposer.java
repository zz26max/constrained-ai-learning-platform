package com.learningplatform.modules.tutoring.service;

import java.util.List;
import com.learningplatform.modules.tutoring.service.TutoringFindings.FailedRule;

/** v2 生成式受限兜底：按请求上下文确定性拼装引导语，替代单一固定模板。文案只含平台措辞与公开检查项标题，不经过模型。 */
final class TutoringComposer {
  private TutoringComposer() {}

  static String compose(int level, List<FailedRule> failed, boolean attemptMissing, boolean noTeacher) {
    String label = failed.isEmpty() ? null : failed.get(0).label();
    StringBuilder text = new StringBuilder();
    text.append(opening(level));
    if (label != null) text.append("自动检查里「").append(label).append("」还没过；");
    if (attemptMissing) text.append("这一层要先看你的「实际尝试」：写清做了什么、卡在哪。");
    if (label != null) text.append(stepByLevel(level, label));
    else text.append("先说说你观察到的现象和已经试过的步骤——现在卡在哪一步？");
    text.append(noTeacher ? "也可以回到课程讲义查阅相关小节，或先运行一次自动检查。"
            : "如果这一层还是卡住，直接向老师求助会更高效。");
    String content = text.toString();
    if (content.codePointCount(0, content.length()) > 800 || TutoringSafety.prohibited(content)
            || TutoringSafety.sensitive(content))
      return noTeacher ? TutoringSafety.SELF_STUDY_TEMPLATE : TutoringSafety.TEMPLATE;
    return content;
  }

  private static String opening(int level) {
    if (level <= 1) return "先不急着要成品，咱们把问题定位出来。";
    if (level == 2) return "我先指个方向，不给成品。";
    return "按这一层的口径，给你一个可以直接执行的下一步。";
  }

  private static String stepByLevel(int level, String label) {
    if (level <= 1) return "说说你现在实际看到的现象——实际显示的和预期差在哪？";
    if (level == 2) return "围绕「" + label + "」猜一个可能的原因，说说你的判断是什么？";
    return "把「" + label + "」对应的这一处改一版，保存后重跑自动检查再回来。先确认：你知道要改哪一处吗？";
  }
}
