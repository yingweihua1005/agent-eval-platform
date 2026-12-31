package com.ai.aqp.grader;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.client.AskSseClient;
import com.ai.aqp.dto.*;
import com.ai.aqp.service.ExecutionService.Task;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 统一离线首判、原答重判和线上盲评。网络派发、额度和防重由调用者的执行日志负责。 */
@Service
@RequiredArgsConstructor
public class GradingService {
    private final AnswerTextGrader grader;
    private final ModelJudge judge;
    private final AskSseClient agent;

    /**
     * 行为裁判只接收获准的最小问答与行为标准，不提供工具、知识或诊断内容。
     * @param task 原始判据
     * @param local 已通过本地硬规则的结果
     * @param seconds 剩余可用秒数
     * @return 保留本地检查和独立模型复核的结果
     */
    public TrialResult behavior(Task task,TrialResult local,int seconds) {
        var spec=task.spec();
        var review=judge.judge(spec.question(),local.answer(),"",spec.gold(),"",seconds);
        return new TrialResult(review.verdict(),review.rationale(),local.answer(),local.trace(),local.checks(),review);
    }

    /**
     * 使用核签后的真实客服事实，不执行旧协议的业务补查。
     * @param task 待评任务
     * @param reply 原始答复
     * @param facts 已核验的签名事实
     * @return 客服断言结果
     */
    public TrialResult aics(Task task,AgentReply reply,com.fasterxml.jackson.databind.JsonNode facts) {
        return AicsGrader.combine(task.spec(), facts, grader.grade(task.spec(),reply.answer(),reply.trace()));
    }

    /** 线上样本只评现有答复，不能虚构金标或以反馈分数代替裁判。
     * @param sample 已授权脱敏的实际样本
     * @return 与离线语义评分一致的维度及版本
     */
    public Review online(OnlineSample sample){
        return judge.judge(sample.question(),sample.answer(),sample.evidence(),null,sample.tools());
    }

    /**
     * 只在核验结束后进入判分，金标调用已在入口登记。
     * @param task 原试次与冻结判据
     * @param reply 保存过的响应
     * @param remaining 裁判可用秒数
     * @return 最终判定及裁判账单
     */
    public TrialResult score(Task task,AgentReply reply,int remaining){
        var spec=task.spec();
        //按用例文本规则检查回答
        var result = grader.grade(spec, reply.answer(), reply.trace());
        // 文本层没有可判的硬性规则时记为 NA，交由金标或其他证据层给出结论。
        String text="UNKNOWN".equals(result.verdict())?"NA":result.verdict();
        TrialResult answer=result;
        var gold = spec.gold();
        // 仅有金标时才调用模型裁判。evidence 用于核对知识，工具摘要单独说明调用状态。
        if (gold != null) {
            var review = judge.judge(spec.question(), reply.answer(), reply.evidence(), gold,
                    reply.trace()!=null && reply.trace().receipt()!=null ? reply.trace().receipt().tools() : "",remaining);
            // 即使文本失败，仍保留裁判意见和用量。合并时文本 FAIL 优先于裁判的任何结论，包括 ERROR。
            boolean broken = "FAIL".equals(result.verdict());
            String verdict = broken ? "FAIL" : review.verdict();
            answer=new TrialResult(verdict, (broken ? "关键词检查未通过 · " : "") + review.rationale(),
                    reply.answer(), reply.trace(), result.checks(), review);
        }
        return new com.ai.aqp.grader.EvidenceGrader().combine(spec,answer,text,task.id().trialId(),agent);
    }

}
