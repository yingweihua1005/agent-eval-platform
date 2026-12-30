package com.ai.aqp.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.ai.aqp.config.AqpProperties;
import com.ai.aqp.dto.CaseItem;
import com.ai.aqp.dto.CaseSpec;
import com.ai.aqp.dto.RunPreview;
import com.ai.aqp.dto.RunRequest;
import com.ai.aqp.exception.EvaluationException;
import com.ai.aqp.repository.CaseRevisionRepository;
import com.ai.aqp.repository.SuiteSnapshotRepository;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 验证预检对规模、判据、重复题目与复测来源的检查。
 *
 * <p>预检守住批量边界，禁止矛盾规则、重复选题和伪造复测来源。</p>
 */
class RunPlannerTest {

    private final RunPlanner planner = new RunPlanner(
            new AqpProperties("test-password-1234", 8080, "", "", "test"),
            new com.ai.aqp.config.JudgeProperties("", "", ""), mock(com.ai.aqp.grader.JudgePolicies.class), new CaseValidator(mock(CaseRevisionRepository.class)), mock(SuiteSnapshotRepository.class));
    private final List<CaseItem> cases = IntStream.range(0, 51)
            .mapToObj(i -> new CaseItem(null, 0, new CaseSpec("问题" + i, List.of("词"), List.of()))).toList();

    /**
     * 预检不带父批次的新任务，若计划器尝试读取父记录则立即令测试失败。
     *
     * @param items 按提交顺序排列的用例
     * @param repeats 每题重复执行次数
     * @return 通过计划校验的批次预览
     */
    private RunPreview preview(List<CaseItem> items, int repeats) {
        return planner.preview(new RunRequest(items, repeats, null, List.of(), null), id -> {
            throw new AssertionError("新批次不应读取父记录");
        });
    }

    /** 验证临时题新批次允许 50 题各执行两次，超出 50 题或 100 个试次均被拒绝。 */
    @Test
    void limitsAreCheckedBeforeEnqueue() {
        assertThat(preview(cases.subList(0, 50), 2).total()).isEqualTo(100);
        assertThatThrownBy(() -> preview(cases, 1)).isInstanceOf(EvaluationException.class);
        assertThatThrownBy(() -> preview(cases.subList(0, 21), 5)).isInstanceOf(EvaluationException.class);
    }

    /** 互相矛盾的规则和重复选择的题目都不能入队。 */
    @Test
    void contradictoryRulesAndDuplicatesAreRejected() {
        var invalid = new CaseItem(null, 0, new CaseSpec("查订单", List.of("订单"), List.of("订单")));
        assertThatThrownBy(() -> preview(List.of(invalid), 1)).hasMessageContaining("必含词");
        var item = cases.getFirst();
        assertThatThrownBy(() -> preview(List.of(item, item), 1)).hasMessageContaining("重复用例");
    }

    /** 同一父试次不能在一次部分复测中被重复指定。 */
    @Test
    void sameTrialCannotBeRetriedTwiceInOneBatch() {
        var id = UUID.randomUUID();
        var retry = new RunRequest(cases.subList(0, 2), 1, UUID.randomUUID(), List.of(id, id), null);
        assertThatThrownBy(() -> planner.preview(retry, ignored -> null)).hasMessageContaining("原批失败");
    }
}
