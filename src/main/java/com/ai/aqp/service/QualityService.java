package com.ai.aqp.service;

import com.ai.aqp.dto.*;
import com.ai.aqp.repository.QualityRepository.Link;
import java.util.*;

/** 定义在线抽检、策略变更、金标导入和问题复测操作。 */
public interface QualityService {
    /**
     * 汇总当前策略、所选版本的分组指标与可选的跨版本近期样本。
     *
     * @param version 质检策略版本号
     * @param samples 是否附带样本明细
     * @return 策略、分组指标与可选的质检样本
     * @param turn 人工队列跳转时指定的在线轮次
     * @param page 从零开始的页码
     * @param status 样本状态或差评
     * @param from 起始毫秒
     * @param until 截止毫秒，不包含
     */
    Map<String,Object> dashboard(Long version,boolean samples,int page,String status,long from,long until,UUID turn);
    /**
     * 查询原始来源与复测的关联，未关联时为空。
     *
     * @param id 样本来源或验证批次编号
     * @return 原始来源与复测的关联，未关联时为空
     */
    Optional<Link> link(UUID id);
    /**
     * 重试裁判异常的样本。
     *
     * <p>尝试重新排队评分失败的样本，返回是否成功。</p>
     *
     * @param id 待重试样本的轮次编号
     * @return 是否成功重新入队
     */
    boolean retry(UUID id);
    /**
     * 保存并返回新版本质检策略。
     *
     * @param input 在线抽样和检索分组策略
     * @return 新版本质检策略
     */
    ReviewPolicy change(ReviewPolicy input);
    /**
     * 导入业务金标用例。
     *
     * @return 业务金标用例
     */
    List<CaseItem> importGold();
    /**
     * 将问题转为用例并发起首次验证。
     *
     * @param input 将问题样本转入题库的请求
     * @return 验证批次回执
     */
    RunReceipt promote(Promotion input);
}
