package com.monitor;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;

public final class Models {

    public static final MathContext MC = MathContext.DECIMAL128;
    public static final BigDecimal HUNDRED = new BigDecimal("100");

    public record Snapshot(
            LocalDate day,
            String host,
            BigDecimal usedGb,
            BigDecimal totalGb,
            BigDecimal inodePct
    ) {
        public BigDecimal utilPct() {
            return usedGb.divide(totalGb, MC).multiply(HUNDRED, MC);
        }

        public BigDecimal remainingGb() {
            return totalGb.subtract(usedGb);
        }
    }

    public record Alert(
            LocalDate day,
            String ruleId,
            String host,
            String message,
            String explanation
    ) {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = UtilizationConfig.class, name = "utilization_pct"),
            @JsonSubTypes.Type(value = DailyGrowthConfig.class, name = "daily_growth_gb"),
            @JsonSubTypes.Type(value = DaysToFullConfig.class, name = "days_to_full"),
            @JsonSubTypes.Type(value = InodeDivergenceConfig.class, name = "inode_divergence")
    })
    public sealed interface RuleConfig permits
            UtilizationConfig, DailyGrowthConfig, DaysToFullConfig, InodeDivergenceConfig {
        String id();
        String host();
    }

    public record UtilizationConfig(
            String id,
            String host,
            @JsonProperty("threshold_pct") BigDecimal thresholdPct,
            @JsonProperty("hysteresis_pct") BigDecimal hysteresisPct
    ) implements RuleConfig {}

    public record DailyGrowthConfig(
            String id,
            String host,
            @JsonProperty("min_delta_gb") BigDecimal minDeltaGb,
            @JsonProperty("streak_days") int streakDays
    ) implements RuleConfig {}

    public record DaysToFullConfig(
            String id,
            String host,
            @JsonProperty("lookback_days") int lookbackDays,
            @JsonProperty("max_days_left") BigDecimal maxDaysLeft
    ) implements RuleConfig {}

    public record InodeDivergenceConfig(
            String id,
            String host,
            @JsonProperty("min_gap_pct") BigDecimal minGapPct
    ) implements RuleConfig {}

    public static String fmtNum(BigDecimal val) {
        return val.stripTrailingZeros().toPlainString();
    }
}