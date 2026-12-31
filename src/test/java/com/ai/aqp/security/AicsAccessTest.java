package com.ai.aqp.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 核对筛选菜单和直接调用接口遵循相同的项目角色边界。 */
class AicsAccessTest {
    /** 评测与审核均可读历史，写操作区分管理员、编辑和独立审核人。 */
    @Test
    void checkRoleBoundaries() {
        var editor=new Member("evaluator","evaluator",1,"local","工作台",true);
        var reviewer=new Member("reviewer","reviewer",1,"local","工作台",true);
        var admin=new Member("admin","admin",1,"local","工作台",false);
        for (var actor : java.util.List.of(editor,reviewer,admin)) {
            for (var path : java.util.List.of("duels/diagnostic","duels/history","quality/links/id","console/experiments"))
                assertTrue(LocalAccessFilter.allowed(actor,"/aqp/v1/"+path,true));
            for (var path : java.util.List.of("duels/plan","quality/import","runs/plan","console/experiments"))
                assertEquals(actor!=reviewer, LocalAccessFilter.allowed(actor,"/aqp/v1/"+path,false));
            assertEquals(actor==reviewer,LocalAccessFilter.allowed(actor,"/aqp/v1/workflow/report-reviews",false));
            assertEquals(actor==admin,LocalAccessFilter.allowed(actor,"/aqp/v1/duels/targets",false));
            assertEquals(actor==admin,LocalAccessFilter.allowed(actor,"/aqp/v1/management/settings",true));
        }
    }
}
