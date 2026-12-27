package com.ai.aqp.service;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.SuiteRequest;
import com.ai.aqp.dto.SuiteSnapshot;
import java.util.List;
import java.util.UUID;

/** 题库与固定题集的业务入口。 */
public interface AssetService {

    /** 每题的最新修订。 */
    List<CaseItem> cases();

    /** 新增题目或追加修订。 */
    CaseItem save(CaseItem item, UUID key);

    /** 最近的固定题集。 */
    List<SuiteSnapshot> suites();

    /** 校验修订并保存固定题集。 */
    SuiteSnapshot freeze(SuiteRequest suite, UUID key);
}
