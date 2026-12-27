package com.ai.aqp.service;

import com.ai.aqp.dto.*;
import com.ai.aqp.repository.QualityRepository.Link;
import java.util.*;

/** 设置盲评、导入金标、确认问题并在原靶场发起验证。 */
public interface QualityService {
    /** 汇总策略历史、连接状态和指定版本的实验指标。 */
    Map<String,Object> dashboard(Long version,boolean samples);
    /** 查找来源与验证批次之间的关联。 */
    Optional<Link> link(UUID id);
    /** 尝试重新排队评分失败的样本，返回是否成功。 */
    boolean retry(UUID id);
    /** 校验并追加策略版本。 */
    ReviewPolicy change(ReviewPolicy input);
    /** 导入内置用例并返回对应修订。 */
    List<CaseItem> importGold();
    /** 把异常样本转为回归题并返回验证批次。 */
    RunReceipt promote(Promotion input);
}
