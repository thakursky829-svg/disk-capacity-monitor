package com.monitor;

import com.monitor.Models.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import static com.monitor.Models.MC;
import static com.monitor.Models.fmtNum;

public final class RuleEvaluators {

    public interface RuleEvaluator {
        String host();
        Optional<Alert> evaluate(Snapshot snap);
    }

    public static RuleEvaluator create(RuleConfig config) {
        if (config instanceof UtilizationConfig c) return new UtilizationRule(c);
        if (config instanceof DailyGrowthConfig c) return new DailyGrowthRule(c);
        if (config instanceof DaysToFullConfig c) return new DaysToFullRule(c);
        if (config instanceof InodeDivergenceConfig c) return new InodeDivergenceRule(c);
        throw new IllegalArgumentException("Unsupported rule config: " + config);
    }

    public static final class UtilizationRule implements RuleEvaluator {
        private final UtilizationConfig cfg;
        private final BigDecimal resetLevel;
        private boolean inAlert = false;

        public UtilizationRule(UtilizationConfig cfg) {
            this.cfg = cfg;
            this.resetLevel = cfg.thresholdPct().subtract(cfg.hysteresisPct());
        }

        @Override
        public String host() { return cfg.host(); }

        @Override
        public Optional<Alert> evaluate(Snapshot snap) {
            BigDecimal util = snap.utilPct();
            if (inAlert) {
                if (util.compareTo(resetLevel) < 0) {
                    inAlert = false;
                }
                return Optional.empty();
            }
            if (util.compareTo(cfg.thresholdPct()) >= 0) {
                inAlert = true;
                String msg = "utilization_pct >= " + fmtNum(cfg.thresholdPct()) + "%";
                String exp = "util=" + util.setScale(2, RoundingMode.HALF_UP) + "% >= " + fmtNum(cfg.thresholdPct()) + "%";
                return Optional.of(new Alert(snap.day(), cfg.id(), cfg.host(), msg, exp));
            }
            return Optional.empty();
        }
    }

    public static final class DailyGrowthRule implements RuleEvaluator {
        private final DailyGrowthConfig cfg;
        private Snapshot prevSnap = null;
        private int streak = 0;
        private boolean inAlert = false;

        public DailyGrowthRule(DailyGrowthConfig cfg) {
            this.cfg = cfg;
        }

        @Override
        public String host() { return cfg.host(); }

        @Override
        public Optional<Alert> evaluate(Snapshot snap) {
            if (prevSnap == null) {
                prevSnap = snap;
                return Optional.empty();
            }

            long dayGap = ChronoUnit.DAYS.between(prevSnap.day(), snap.day());
            if (dayGap == 1) {
                BigDecimal delta = snap.usedGb().subtract(prevSnap.usedGb());
                if (delta.compareTo(cfg.minDeltaGb()) >= 0) {
                    streak++;
                } else {
                    streak = 0;
                    inAlert = false;
                }
            } else {
                streak = 0;
                inAlert = false;
            }

            prevSnap = snap;

            if (streak >= cfg.streakDays() && !inAlert) {
                inAlert = true;
                String msg = "daily_growth_gb >= " + fmtNum(cfg.minDeltaGb()) + "GB (" + cfg.streakDays() + "d)";
                String exp = "streak=" + streak + "d >= " + cfg.streakDays() + "d";
                return Optional.of(new Alert(snap.day(), cfg.id(), cfg.host(), msg, exp));
            }
            return Optional.empty();
        }
    }

    public static final class DaysToFullRule implements RuleEvaluator {
        private final DaysToFullConfig cfg;
        private Snapshot prevSnap = null;
        private final Deque<BigDecimal> transitions = new ArrayDeque<>();
        private boolean inAlert = false;

        public DaysToFullRule(DaysToFullConfig cfg) {
            this.cfg = cfg;
        }

        @Override
        public String host() { return cfg.host(); }

        @Override
        public Optional<Alert> evaluate(Snapshot snap) {
            if (prevSnap == null) {
                prevSnap = snap;
                return Optional.empty();
            }

            long dayGap = ChronoUnit.DAYS.between(prevSnap.day(), snap.day());
            BigDecimal dailyDelta = snap.usedGb()
                    .subtract(prevSnap.usedGb())
                    .divide(BigDecimal.valueOf(dayGap), MC);

            if (transitions.size() == cfg.lookbackDays()) {
                transitions.removeFirst();
            }
            transitions.addLast(dailyDelta);
            prevSnap = snap;

            if (transitions.size() < cfg.lookbackDays()) {
                return Optional.empty();
            }

            BigDecimal sum = BigDecimal.ZERO;
            for (BigDecimal d : transitions) {
                sum = sum.add(d);
            }
            BigDecimal avgGrowth = sum.divide(BigDecimal.valueOf(transitions.size()), MC);

            if (avgGrowth.compareTo(BigDecimal.ZERO) <= 0) {
                inAlert = false;
                return Optional.empty();
            }

            BigDecimal daysLeft = snap.remainingGb().divide(avgGrowth, MC);
            if (daysLeft.compareTo(cfg.maxDaysLeft()) <= 0) {
                if (!inAlert) {
                    inAlert = true;
                    String msg = "days_to_full <= " + fmtNum(cfg.maxDaysLeft()) + "d (" + cfg.lookbackDays() + "d)";
                    String exp = "avg_growth=" + avgGrowth.setScale(2, RoundingMode.HALF_UP)
                            + "GB/d, rem=" + fmtNum(snap.remainingGb()) + "GB -> "
                            + daysLeft.setScale(2, RoundingMode.HALF_UP) + "d <= " + fmtNum(cfg.maxDaysLeft()) + "d";
                    return Optional.of(new Alert(snap.day(), cfg.id(), cfg.host(), msg, exp));
                }
            } else {
                inAlert = false;
            }
            return Optional.empty();
        }
    }

    public static final class InodeDivergenceRule implements RuleEvaluator {
        private final InodeDivergenceConfig cfg;
        private Snapshot prevSnap = null;
        private Boolean prevBelow = null;

        public InodeDivergenceRule(InodeDivergenceConfig cfg) {
            this.cfg = cfg;
        }

        @Override
        public String host() { return cfg.host(); }

        @Override
        public Optional<Alert> evaluate(Snapshot snap) {
            BigDecimal gap = snap.inodePct().subtract(snap.utilPct());
            boolean isAboveOrEq = gap.compareTo(cfg.minGapPct()) >= 0;

            Optional<Alert> alert = Optional.empty();
            boolean isConsecutive = prevSnap != null
                    && ChronoUnit.DAYS.between(prevSnap.day(), snap.day()) == 1;

            if (isConsecutive && Boolean.TRUE.equals(prevBelow) && isAboveOrEq) {
                String msg = "inode_divergence >= " + fmtNum(cfg.minGapPct()) + "%";
                String exp = "inode=" + fmtNum(snap.inodePct()) + "% - util="
                        + snap.utilPct().setScale(2, RoundingMode.HALF_UP) + "% = "
                        + gap.setScale(2, RoundingMode.HALF_UP) + "% >= " + fmtNum(cfg.minGapPct()) + "%";
                alert = Optional.of(new Alert(snap.day(), cfg.id(), cfg.host(), msg, exp));
            }

            prevSnap = snap;
            prevBelow = !isAboveOrEq;
            return alert;
        }
    }
}