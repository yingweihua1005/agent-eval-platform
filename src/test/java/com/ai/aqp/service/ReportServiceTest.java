package com.ai.aqp.service;

import com.ai.aqp.dto.*;
import com.ai.aqp.dto.Workflow.Lineage;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.service.impl.ReportService;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证同一用例重复执行时的证据保留与跨批次配对。
 *
 * <p>同一题的五个试次必须保留五份证据，缺失和重复均不能让差异看起来更好。</p>
 */
class ReportServiceTest {
    private final CaseItem item = new CaseItem(UUID.randomUUID(),1,new CaseSpec("期限",List.of("一年"),List.of()));
    private final List<Lineage> slots = new ArrayList<>();

    /**
     * 构造同一用例重复执行的批次，同时清空并重建共享的来源列表，按执行位置分配根试次。
     *
     * @param id 测试批次编号，同时用作各试次编号的前缀
     * @param results 按试次排列的判分结果
     * @return 包含同题多次执行的批次明细
     */
    private RunDetail batch(String id, String... results) {
        slots.clear();
        List<TrialDetail> rows = new ArrayList<>();
        for (int n=0;n<results.length;n++) {
            String trial = id+n;
            slots.add(new Lineage(trial,"root"+n,"parent"+n,n+1));
            rows.add(new TrialDetail(trial,n+1,item,"DONE",1L,
                    new TrialResult(results[n],"","",null,List.of())));
        }
        return new RunDetail(new RunInfo(id,"","DONE",new RunPlan("build",8090,"v1",null),""),rows);
    }

    /** 五次失败应逐一配对，重复的根试次必须拒绝。 */
    @Test
    void repeatedFailureKeepsEveryPair() {
        var a=batch("a","FAIL","FAIL","FAIL","FAIL","FAIL");
        // 下一次构造批次会重置共享列表，先复制基线来源，才能验证两侧独立配对。
        var left=List.copyOf(slots);
        var b=batch("b","PASS","FAIL","FAIL","FAIL","FAIL");
        var pairs=ReportService.pair(a,left,b,slots);
        assertEquals(5,pairs.size());
        assertEquals("恢复",pairs.getFirst().change());
        assertEquals(4,pairs.stream().filter(p->"稳定失败".equals(p.change())).count());
        slots.set(1,new Lineage("b1","root0","parent1",2));
        assertThrows(EvaluationException.class,()->ReportService.pair(a,left,b,slots));
    }

    /** 对侧缺失的试次仍保留位置并标为不可比。 */
    @Test
    void missingSlotDoesNotReduceDenominator() {
        var a=batch("a","PASS","FAIL","PASS","FAIL");
        var left=List.copyOf(slots);
        var b=batch("b","FAIL","PASS","PASS");
        var pairs=ReportService.pair(a,left,b,slots);
        assertEquals(List.of("新增失败","恢复","稳定通过","不可比"),
                pairs.stream().map(ReportService.Pair::change).toList());
        assertNull(pairs.getLast().after());
    }
}
