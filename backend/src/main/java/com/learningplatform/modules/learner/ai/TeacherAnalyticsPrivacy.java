package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.analytics.dto.OfferingAnalyticsDTOs.KnowledgeStateDistributionDTO;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Suppress complete small-cell partitions, their complementary totals, and unapproved labels. */
final class TeacherAnalyticsPrivacy {
    static final int K=5;
    private static final String[] LABELS={"基本掌握","需要练习","学习中","证据不足"};
    // Controlled platform vocabulary, never free-text teacher/student issue descriptions.
    private static final Map<String,String> ISSUE_LABELS=Map.of(
            "layout_overflow","布局溢出","flex_alignment","弹性对齐","box_model","盒模型");
    // Exact, fixed titles of the built-in curriculum, never the teacher's arbitrary title or substring.
    private static final Set<String> TOPICS=Set.of("文档结构","语义化标签","超链接与图片","选择器优先级","盒模型",
            "Flexbox 布局","变量与数据类型","函数定义","事件处理","媒体查询","Flexbox 实践","项目结构");
    private static final List<String> ALIASES=List.of("甲","乙","丙","丁","戊","己");
    private TeacherAnalyticsPrivacy(){}

    static List<String> distribution(KnowledgeStateDistributionDTO d,int cohort){
        int[] counts={d.basicallyMastered(),d.needsPractice(),d.learning(),d.insufficientEvidence()};
        if(cohort<K||java.util.Arrays.stream(counts).sum()!=cohort)return List.of();
        int populated=0;
        for(int count:counts){
            if(count<0||(count>0&&(count<K||cohort-count<K)))return List.of();
            if(count>0)populated++;
        }
        if(populated<2)return List.of();
        var groups=new ArrayList<String>();
        for(int i=0;i<counts.length;i++)if(counts[i]>0)groups.add(LABELS[i]+"："+band(counts[i]));
        return List.copyOf(groups);
    }
    static String issue(String tag,int confirmed,int cohort){
        return confirmed>=K&&cohort-confirmed>=K?ISSUE_LABELS.get(tag):null;
    }
    static String pointAlias(int index){return "知识点"+ALIASES.get(index);}
    static String controlledTopic(String title){
        return TOPICS.stream().filter(t->t.equals(title)).findFirst().orElse("");
    }
    private static String band(int count){
        if(count<10)return "5–9人";
        if(count<20)return "10–19人";
        if(count<40)return "20–39人";
        return "40人及以上";
    }
}
