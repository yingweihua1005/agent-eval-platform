package com.ai.aqp.service.impl;

import com.ai.aqp.dto.RuleCheck;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 独立行为断言不改变文本观测。 */
class AicsReportTest {
    /** 纯行为题不计文本分母，混合题即使动作失败也保留真实文本结论。 */
    @Test
    void separateText() {
        var action=new RuleCheck("路由动作",true,false,-1,"AICS","MUST","ASK");
        var text=new RuleCheck("文本",true,true,0,"TEXT","MUST","文本");
        assertNull(ReportService.textScore(List.of(action)));
        assertEquals(1,ReportService.textScore(List.of(action,text)));
    }
}
