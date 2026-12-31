package com.ai.aqp.runner;

import com.ai.aqp.client.AgentReply;
import com.ai.aqp.dto.TrialResult;
import com.ai.aqp.observability.EvaluationMetrics;
import com.ai.aqp.runner.ExecutionJournal.Work;
import com.ai.aqp.grader.ModelJudge;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 评测试次执行器。消费调度器或重判入口已领取的任务，按已保存的阶段提问、核验、判分和写回。
 *
 * <p>领取和写回分别交给事务服务处理，等待 Agent 响应期间不会持有队列行锁。</p>
 */
@Component
@RequiredArgsConstructor
public class TrialExecutor {

    private final ExecutionJournal journal;
    private final com.ai.aqp.grader.GradingService grading;
    private final EvaluationMetrics metrics;
    private final com.ai.aqp.client.TargetFleet fleet;
    private final com.ai.aqp.service.RunPlanner planner;
    /**
     * 首判和原答重判共用恢复入口。未收到回执时只进入核账，不以恢复为由再次调用。
     * @param w 已在库中提交的领取凭证和现场
     */
    public void execute(Work w){
        if (ExecutionJournal.aics(w.task())) {
            executeAics(w);
            return;
        }
        var task=w.task();
        AgentReply reply=w.reply();
        switch(w.stage()){
            case "SCORED" -> { publish(w);return; }
            case "AGENT","JUDGING" -> {
                boolean asking=w.stage().equals("AGENT");
                fail(w,reply,asking?"AGENT_UNKNOWN":"JUDGE_UNKNOWN",
                        (asking?"问答":"裁判")+"已登记派发，超时或进程中断，结果待核实");
                return;
            }
            case "CLAIMED" -> {
                var b=task.branch();
                try{
                    // 普通批次与双版本批次都要在问答前核实真实部署，并核对暂停开关。
                    if(b==null || b.environment()==null || planner.aics() || fleet.client(b.port()).timeoutSeconds()==0 ||
                            !planner.environment(fleet.verified(b.port())).equals(b.environment())){
                        fail(w,null,"PREFLIGHT","目标已停用或部署与提交时不一致，未发起问答");return;
                    }
                }catch(com.ai.aqp.exception.EvaluationException ex){
                    fail(w,null,"PREFLIGHT",ex.getMessage());return;
                }
                int remaining=journal.dispatch(w,false);
                if(remaining==-2){fail(w,null,"PREFLIGHT","用例已停用或失效，未发起问答");return;}
                if(remaining<=0){
                    fail(w,null,"AGENT_LIMIT",remaining==0?"当日问答额度已用完，未派发":"预检超时，未派发");return;
                }
                // 问答 它根据当前被测版本选择对应端口，然后向该 Agent 发起提问。ask为调用被测agent的接口，返回AgentReply
                reply=fleet.client(b.port()).ask(task.id().trialId(),task.spec().question(),remaining);
                if(!journal.answered(w,reply))return;
            }
            case "ANSWERED" -> { /* 已存原答，禁止重问。 */ }
            default -> throw new IllegalStateException("无法识别的执行阶段");
        }
        if(reply.aicsProof()!=null){
            fail(w,null,"EVIDENCE","客服回执不能使用旧协议评分");
            return;
        }
        if(reply.error()!=null){
            String problem=reply.error().startsWith("目标已停用")?"AGENT":"AGENT_UNKNOWN";
            fail(w,reply,problem,reply.error());return;
        }
        var trace=reply.trace();
        var branch=task.branch();
        if(!reply.verified() || ("RUN".equals(w.kind()) && (trace==null || !trace.trusted(branch.build())
                || !branch.environment().agent().equals(trace.receipt().snapshot())))){
            finish(w,new TrialResult("UNKNOWN","会话归属或执行回执与冻结版本不一致",reply.answer(),trace,List.of()),"EVIDENCE");
            return;
        }
        int remaining=60;
        if(task.spec().gold()!=null){
            if("RUN".equals(w.kind()) && !planner.environment(branch.environment().agent()).equals(branch.environment())){
                fail(w,reply,"SCORING","裁判配置已变更，保留原答供重判");return;
            }
            remaining=journal.dispatch(w,true);
            if(remaining<=0){
                fail(w,reply,"JUDGE_LIMIT",remaining==0?"当日裁判额度已用完，原答已保存":"整体时限已到，未调用裁判");return;
            }
        }
        TrialResult result;
        try {
            // 判分。一次问答的判分结论与证据
            result=grading.score(task,reply,remaining);
        }catch(RuntimeException ex){
            fail(w,reply,task.spec().gold()==null?"SCORING":"JUDGE_UNKNOWN","判分中断，原答已保存");return;
        }
        var review=result.review();
        String problem=review!=null && "ERROR".equals(review.verdict())?
                (ModelJudge.uncertain(review)?"JUDGE_UNKNOWN":"JUDGE"):"ERROR".equals(result.verdict())?"SCORING":null;
        finish(w,result,problem);
    }

    /**
     * 独立看门狗只续本试次的短租约。失权后中断传输并由数据库拒绝迟到写入。
     * @param w 已领取的客服试次
     */
    private void executeAics(Work w) {
        if ("SCORED".equals(w.stage())) {
            publish(w);
            return;
        }
        var worker=Thread.currentThread();
        var watchdog=Thread.startVirtualThread(()->{
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.sleep(5000);
                    if (!journal.renew(w)) {
                        worker.interrupt();
                        return;
                    }
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException unavailable) {
                worker.interrupt();
            }
        });
        try {
            processAics(w);
        } finally {
            watchdog.interrupt();
        }
    }

    /**
     * 首次问答需要登记，接管只读查试次，重判只使用留存签名材料。
     * @param w 冻结执行现场
     */
    private void processAics(Work w) {
        var task=w.task();
        var b=task.branch();
        AgentReply reply=w.reply();
        if ("RECONCILING".equals(w.stage()) || "JUDGING".equals(w.stage())) {
            fail(w,reply,"JUDGING".equals(w.stage())?"JUDGE_UNKNOWN":"AGENT_UNKNOWN","接管中断，须人工核账");
            return;
        }
        if ("ANSWERED_EXPIRED".equals(w.stage())) {
            // 即使原端口已撤下也能本地收口。只保留原始 RUN，后续由人工授权重判。
            fail(w,null,"JUDGE_BUDGET_EXPIRED","原答已保存，执行时限已过，未调用裁判");
            return;
        }
        if ("EXPIRED".equals(w.stage()) || !planner.aics()) {
            fail(w,null,"PREFLIGHT","执行资格已过期或部署协议已变更");
            return;
        }
        com.ai.aqp.client.AskSseClient endpoint;
        try {
            endpoint=fleet.client("REGRADE".equals(w.kind())?planner.target().agentPort():b.port());
        } catch (com.ai.aqp.exception.EvaluationException unavailable) {
            String problem=switch (w.stage()) {
                case "LOOKUP" -> "AGENT_UNKNOWN";
                case "ANSWERED" -> "SCORING";
                default -> "PREFLIGHT";
            };
            fail(w,null,problem,"目标端口已撤下，停止本次执行");
            return;
        }
        var client=endpoint.aics();
        boolean first="CLAIMED".equals(w.stage());
        if (first || "ANSWERED".equals(w.stage())) {
            try {
                com.ai.aqp.grader.AicsGrader.validate(task.spec(),1);
                if (endpoint.timeoutSeconds()==0 || !(first?planner.matches(b.environment(),fleet.verified(b.port()))
                        :client.authorized(b.environment()))) {
                    fail(w,null,"PREFLIGHT","客服部署已变化或暂停");
                    return;
                }
            } catch (com.ai.aqp.exception.EvaluationException invalid) {
                fail(w,null,"PREFLIGHT","客服能力、授权或冻结版本不匹配");
                return;
            }
        }
        if ("ANSWERED".equals(w.stage()) && reply==null) {
            try {
                reply=journal.restore(w);
            } catch (com.ai.aqp.exception.EvaluationException unavailable) {
                finish(w,new TrialResult("UNKNOWN","原件缺失或已过期",null,null,List.of()),"EVIDENCE");
                return;
            }
        }
        if (first || "LOOKUP".equals(w.stage())) {
            int timeout=first?endpoint.timeoutSeconds():25;
            int budget=first?journal.dispatch(w,false):26;
            if (budget==-2) {
                fail(w,null,"PREFLIGHT","题目或来源原件已失效，未发起问答");
                return;
            }
            if (budget<=1 || timeout<=0) {
                fail(w,null,"AGENT_LIMIT","提交资格不足");
                return;
            }
            reply=client.execute(task,Math.min(timeout,budget-1),first,w.owner());
            if (first && "AGENT_UNKNOWN".equals(reply.error())) {
                if (!journal.reconcile(w)) return;
                reply=client.execute(task,25,false,w.owner());
            }
            if (!journal.answered(w,reply)) return;
        }
        if (reply==null || reply.error()!=null) {
            String code=reply==null?"EVIDENCE":reply.error();
            if (java.util.Set.of("EVIDENCE","EXPIRED","CONFLICT").contains(code)) {
                finish(w,new TrialResult("UNKNOWN","签名或执行证据缺失",null,null,List.of()),code);
            } else {
                fail(w,null,code,"客服调用未完成："+code);
            }
            return;
        }
        try {
            var facts=client.facts(task,reply);
            var result=grading.aics(task,reply,facts);
            if (task.spec().gold()==null || !"PASS".equals(result.verdict())) {
                finish(w,result,null);
                return;
            }
            // 原答已核签。内容和裁判策略必须在收费前重新核准。
            if (!com.ai.aqp.grader.AicsGrader.safe(reply.answer())) {
                fail(w,reply,"PROJECTION_BLOCKED","答复不满足裁判外发要求");
                return;
            }
            if (endpoint.timeoutSeconds()==0 || planner.judgeVersion().isBlank()
                    || !("REGRADE".equals(w.kind())?client.authorized(b.environment())
                    :planner.matches(b.environment(),client.manifest()))) {
                fail(w,reply,"SCORING","目标授权或裁判策略改变");
                return;
            }
            int seconds=journal.dispatch(w,true,reply);
            if (seconds<2) {
                fail(w,reply,seconds==-1?"JUDGE_BUDGET_EXPIRED":"JUDGE_LIMIT","原时限、审核或额度不足，保留已核验原答");
                return;
            }
            var judged=grading.behavior(task,result,Math.min(40,seconds-1));
            String problem="ERROR".equals(judged.verdict()) ?
                    (ModelJudge.uncertain(judged.review())?"JUDGE_UNKNOWN":"JUDGE") : null;
            finish(w,judged,problem);
        } catch (com.ai.aqp.exception.EvaluationException invalid) {
            finish(w,new TrialResult("UNKNOWN","客服原件不可核验",null,null,List.of()),"EVIDENCE");
        }
    }

    /**
     * 异常记录保留既有回答，不能用执行错误抹除问答证据。
     * @param w 执行任务
     * @param reply 收到的响应，尚未收到时为空
     * @param stage 故障环节
     * @param reason 可展示说明
     */
    private void fail(Work w,AgentReply reply,String stage,String reason){
        var r=reply==null?TrialResult.error(reason,null):
                new TrialResult("ERROR",reason,reply.answer(),reply.trace(),List.of());
        finish(w,r,stage);
    }

    /**
     * 写入得分检查点，丢失所有权的执行器立即退出。
     * @param w 当前任务
     * @param result 判分结果
     * @param problem 失败环节，成功为空
     */
    private void finish(Work w,TrialResult result,String problem){
        if(journal.scored(w,result,problem))publish(w);
    }

    /**
     * 仅首次成功写回的原始试次统计耗时。
     * @param w 待发布任务
     */
    private void publish(Work w){
        journal.publish(w).ifPresent(row->metrics.completed(row.getKey().verdict(),row.getValue()));
    }
}
