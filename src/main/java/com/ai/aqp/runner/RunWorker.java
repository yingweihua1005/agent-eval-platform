package com.ai.aqp.runner;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 调度离线任务。单次执行与重判共用执行器和评分服务。 */
@Component
@RequiredArgsConstructor
public class RunWorker {
    private final ExecutionJournal journal;
    private final TrialExecutor executor;
    /** 仅限制当前实例的在途任务，仍由数据库保证批次内串行。 */
    @Value("${AQP_WORKERS:1}") private int concurrency=1;
    private final java.util.concurrent.atomic.AtomicInteger active=new java.util.concurrent.atomic.AtomicInteger();

    /** 按空闲名额领取，不预取排队。暂停或重启后，第一轮即扫描过期任务。 */
    @Scheduled(fixedDelayString="${AQP_POLL_MS:300}")
    public void next(){
        //  计算剩余并发名额
        int slots=Math.clamp(concurrency,1,8)-active.get();
        //// 有几个空闲名额，就最多领取几个任务
        for(int i=0;i<slots;i++){
            // 从数据库领取任务
            var work=journal.claim();
            if(work.isEmpty())return;
            // 正在执行的任务数 +1
            active.incrementAndGet();
            // 创建虚拟线程异步执行任务
            Thread.startVirtualThread(()->{
                try { executor.execute(work.get()); }
                catch(RuntimeException error){
                    org.slf4j.LoggerFactory.getLogger(getClass()).error("执行等待恢复 试次={} 类型={}",
                            work.get().task().id().trialId(),error.getClass().getName());
                }finally{
                    // 无论成功还是失败，都释放并发名额
                    active.decrementAndGet();}
            });
        }
    }

}
