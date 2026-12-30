package com.ai.aqp.service;

import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.SuiteRequest;
import com.ai.aqp.dto.SuiteSnapshot;
import java.util.List;
import java.util.UUID;

/** 定义用例修订管理和固定题集发布能力。 */
public interface AssetService {

    /**
     * 查询题库中各题的最新修订。
     *
     * @return 题库中各题的最新修订
     */
    List<CaseItem> cases();

    /**
     * 保存用例并生成修订。
     *
     * @param item 评测用例及其修订信息
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 已持久化的用例及修订号
     */
    CaseItem save(CaseItem item, UUID key);

    /**
     * 查询最近冻结的题集快照。
     *
     * @return 最近冻结的题集快照
     */
    List<SuiteSnapshot> suites();

    /**
     * 将有序用例冻结为可供批次引用的题集快照。
     *
     * @param suite 题集名称和有序用例
     * @param key 提交幂等键，用于识别同一次操作的重试
     * @return 可供批次引用的题集快照
     */
    SuiteSnapshot freeze(SuiteRequest suite, UUID key);
}
