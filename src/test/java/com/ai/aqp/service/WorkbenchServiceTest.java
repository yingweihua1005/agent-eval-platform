package com.ai.aqp.service;

import com.ai.aqp.security.Member;
import com.ai.aqp.controller.WorkbenchController.*;
import com.ai.aqp.dto.RetrievalProfile;
import com.ai.aqp.dto.ReviewPolicy;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.QualityRepository;
import com.ai.aqp.service.impl.WorkbenchService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 核对工作台人工复核、问题分流和策略变更的权限及版本边界。
 *
 * <p>复核与分流操作不可通过伪造来源、角色或过期策略绕过约束。</p>
 */
class WorkbenchServiceTest {
    private final JdbcTemplate db=mock(JdbcTemplate.class);
    private final QualityRepository repository=mock(QualityRepository.class);
    private final QualityService quality=mock(QualityService.class);
    private final WorkbenchService service=new WorkbenchService(db,null,quality,repository);

    /** 独立质检不能由编辑提交，审核人也不能录入自己的待审材料。 */
    @Test void separatesRoles() {
        var input=new Inspection("TRIAL",UUID.randomUUID(),"PASS","有充分依据","NONE");
        assertThrows(EvaluationException.class,()->service.inspect(input,new Member("testuser","evaluator",1,"project","项目",false)));
        assertThrows(EvaluationException.class,()->service.handoff(new Handoff("记录","问题","答复"),new Member("testuser","reviewer",1,"project","项目",false)));
        verifyNoInteractions(db);
    }

    /** 不存在的来源返回失败，不能保存无来源意见。 */
    @Test void rejectsMissingSource() {
        var input=new Inspection("ONLINE",UUID.randomUUID(),"FAIL","缺少依据","UNSUPPORTED");
        assertThrows(EvaluationException.class,()->service.inspect(input,new Member("testuser","reviewer",1,"project","项目",false)));
    }

    /** 新实验不得覆盖既有分流或修改当前抽样比例。 */
    @Test void rejectsPolicyDrift() {
        var a=new RetrievalProfile(3,10,false,true,0,0,3);
        var b=new RetrievalProfile(5,10,false,true,0,0,3);
        var input=new ReviewPolicy(5,10,true,50,"test",a,b,null,null);
        var form=new Experiment("对照","CSAT",20,7,"观察满意度",input);
        // 第一次模拟分流尚未停止，第二次模拟分流已停但抽样比例变化。两次都应在保存新策略前被拒绝。
        when(repository.current()).thenReturn(input,new ReviewPolicy(5,0,false,50,"test",a,b,null,null));
        assertThrows(EvaluationException.class,()->service.experiment(form,new Member("testuser","evaluator",1,"project","项目",false)));
        assertThrows(EvaluationException.class,()->service.experiment(form,new Member("testuser","evaluator",1,"project","项目",false)));
        verifyNoInteractions(quality,db);
    }

    /** 直接提交常见联系方式或证件号时应在写入前拒绝，异常说明不能回显原文。 */
    @Test void refusesPersonalDataBeforeStorage() {
        var editor=new Member("person","evaluator",1,"project","项目",false);
        for(String value:new String[]{"138 0000 0000","person@example.invalid","11010120000101001X"}) {
            var error=assertThrows(EvaluationException.class,()->service.handoff(new Handoff("工单","请联系"+value,"收到"),editor));
            assertFalse(error.getMessage().contains(value));
        }
        verifyNoInteractions(db);
    }

    /** 只读人员不能录入或质检，管理员不能代替审核员做独立判定。 */
    @Test void limitsViewerAndAdmin() {
        var reader=new Member("reader","viewer",1,"project","项目",false);
        var admin=new Member("manager","admin",1,"project","项目",false);
        var check=new Inspection("TRIAL",UUID.randomUUID(),"PASS","有充分依据","NONE");
        assertThrows(EvaluationException.class,()->service.handoff(new Handoff("单号","问题","回答"),reader));
        assertThrows(EvaluationException.class,()->service.inspect(check,reader));
        assertThrows(EvaluationException.class,()->service.inspect(check,admin));
        verifyNoInteractions(db);
    }
}
