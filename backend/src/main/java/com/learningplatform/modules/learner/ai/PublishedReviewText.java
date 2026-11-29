package com.learningplatform.modules.learner.ai;

import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Conservative protection for free-text feedback, in addition to the database column allowlist. */
final class PublishedReviewText {
    private PublishedReviewText(){}
    private static final Pattern QUOTED_OR_CODE=Pattern.compile(
            "(?isu)([`~\"“”‘’「」『』<>{}]|https?://|\\b(?:SELECT|INSERT INTO|CREATE TABLE|function|const|public class)\\b|=>|"
                    +"(?:学生|你的|提交的)(?:原文|正文|作答|答案|代码|作品)|(?:原文|作答|答案|代码|提交内容)\\s*[:：]|"
                    +"student(?:'s)?\\s+(?:answer|response|code)|(?:submission|answer|code)\\s*[:=])");
    private static final Pattern SCORE=Pattern.compile(
            "(?iu)(\\p{N}|成绩|得分|分数|总分|满分|扣分|加分|及格|百分|等级|评级|评定为|评为|分档|档次|"
                    +"[A-F][+-]?\\s*(?:等|级|档)|[零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾]+\\s*分|\\b(?:score|grade|marks?|points?|rating)\\b)");
    private static final Pattern OUTPUT_SCORE=Pattern.compile(
            "(?iu)(?:成绩|得分|分数|总分|满分|扣分|加分|及格|等级|评级|评为|评定为|分档|档次|[A-F][+-]?\\s*(?:等|级|档)|\\b(?:score|grade|marks?|rating)\\b|"
                    +"[\\p{N}零〇一二两三四五六七八九十百千万壹贰叁肆伍陆柒捌玖拾]+\\s*分(?!钟|析|解|支))");

    /** Skip quoted/source-like fields entirely; omit numeric/score-bearing clauses. */
    static String safe(String value,int limit){
        String raw=Objects.toString(value,"");
        if(QUOTED_OR_CODE.matcher(raw).find())return "";
        String clean=GeneralAiText.safe(raw,Integer.MAX_VALUE);
        String filtered=Arrays.stream(clean.split("(?<=[。！？；;!?\\r\\n])"))
                .map(String::strip)
                .filter(s->!s.isBlank()&&!SCORE.matcher(s).find())
                .collect(Collectors.joining(" "));
        return GeneralAiText.safe(filtered,limit);
    }
    static boolean acceptsOutput(String text){return text!=null&&!OUTPUT_SCORE.matcher(text).find();}
}
