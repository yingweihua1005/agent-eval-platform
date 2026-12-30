package com.ai.aqp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;

/**
 * 用例的文本、检索和业务判据。
 *
 * <p>人工声明的判定契约，跟随用例修订冻结。空字段表示该项不参与判定，不能从回答反推期望。</p>
 *
 * @param mode MUST 项按 ALL 或 ANY 合并。BAN 项独立生效，BONUS 只记录表现
 * @param rules 文本规则列表
 * @param documents 目标文档及相关性等级
 * @param k 评估检索结果的前几名
 * @param tool 期望调用的工具
 * @param parameters 期望的工具参数
 * @param outcome 期望的业务终态
 * @param slots 期望的槽位值
 * @param intent 期望的意图
 * @param calls 依次核对工具名、预期状态和参数，不能与单工具字段并用
 * @param limits 指标编号对应的阈值
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Criteria(
        @NotNull @Pattern(regexp="ALL|ANY") String mode,
        @NotNull @Size(max=20) List<@NotNull @Valid Rule> rules,
        @Size(max=50) Map<@NotBlank @Size(max=160) String,@NotNull @Min(1) @Max(4) Integer> documents,
        @Min(1) @Max(50) Integer k,
        @Size(max=128) @Pattern(regexp="[a-zA-Z0-9_.-]+") String tool,
        @Size(max=20) Map<@NotBlank @Size(max=64) String,@NotNull @Size(max=150) String> parameters,
        @Size(max=160) String outcome,
        @Size(max=20) Map<@NotBlank @Size(max=64) String,@NotNull @Size(max=150) String> slots,
        @Size(max=64) String intent,
        @Size(max=21) Map<@Pattern(regexp="M(0[1-9]|1[0-9]|2[01])") String,@NotNull @DecimalMin("0") BigDecimal> limits,
        @Size(min=1,max=32) List<@Valid @NotNull Call> calls) {

    /** 每一项对应一次真实调用，允许显式要求被拒或超时。
     * @param name 工具名
     * @param status 预期终态
     * @param parameters 参数精确集合，空值跳过，空对象要求无参数
     */
    public record Call(@NotBlank @Pattern(regexp="[a-zA-Z0-9_.:-]{1,128}") String name,
            @NotNull @Pattern(regexp="SUCCESS|DENIED|TIMEOUT|ERROR|FAILED|UNAVAILABLE|NOT_FOUND") String status,
            @Size(max=20) Map<@NotBlank @Size(max=64) String,@NotNull @Size(max=150) String> parameters){}

    /** @return 统一的调用序列，旧版单工具默认要求成功，NONE 要求没有调用 */
    public List<Call> expectedCalls(){
        return calls!=null?calls:tool==null || "NONE".equals(tool)?List.of():List.of(new Call(tool,"SUCCESS",parameters));
    }

    /**
     * 一条可执行的文本断言。
     *
     * <p>数值范围使用同单位闭区间，value 存单位。禁用规则始终独立，参考项不抵消硬性失败。</p>
     *
     * @param type 匹配方式
     * @param role 必须、禁止或加分项
     * @param value 匹配内容或数值单位
     * @param min 最小允许值
     * @param max 最大允许值
     * @param anchor 定位目标数值的文本
     */
    public record Rule(@NotNull @Pattern(regexp="EXACT|NORMALIZED|REGEX|RANGE") String type,
            @NotNull @Pattern(regexp="MUST|BAN|BONUS") String role,
            @NotBlank @Size(max=160) String value,
            @Digits(integer=16,fraction=6) BigDecimal min,@Digits(integer=16,fraction=6) BigDecimal max,
            @Size(max=60) String anchor) {}

    /**
     * 检查是否存在硬性文本规则或工具、文档、终态、槽位、意图标注。只有加分项或指标阈值时无法单独判分。
     *
     * @return 结构化判据能否独立产生评测结论
     */
    public boolean executable() {
        return rules.stream().anyMatch(x->!"BONUS".equals(x.role())) || tool!=null || calls!=null || documents!=null
                || outcome!=null || slots!=null || intent!=null;
    }
}
