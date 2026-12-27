package com.ai.aqp.service;

import com.ai.aqp.dto.RunDetail;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunReceipt;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.dto.RunSubmission;
import com.ai.aqp.dto.RunSummary;
import com.ai.aqp.dto.RunTarget;
import com.ai.aqp.dto.TrialDetail;
import java.util.List;
import java.util.UUID;

/** 批次计划、调度与报告的业务入口。 */
public interface RunService {

    /** 读取当前靶场与规则版本。 */
    RunTarget target();

    /** 预检，不写库也不调用靶场。 */
    RunPreview preview(RunRequest request);

    /** 复核计划并创建执行记录。 */
    RunReceipt submit(RunSubmission submission, UUID key);

    /** 读取最近批次。 */
    List<RunSummary> recent();

    /** 读取批次及全部执行明细。 */
    RunDetail detail(UUID id);

    /** 读取指定执行的证据。 */
    TrialDetail evidence(UUID id);

    /** 停止后续派发，允许已发请求收尾。 */
    void cancel(UUID id);
}
