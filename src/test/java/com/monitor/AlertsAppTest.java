package com.monitor;

import com.monitor.Models.*;
import com.monitor.RuleEvaluators.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AlertsAppTest {

    private static Snapshot snap(String day, String host, String used, String total, String inode) {
        return new Snapshot(
                LocalDate.parse(day), host,
                new BigDecimal(used), new BigDecimal(total), new BigDecimal(inode)
        );
    }

    @Test
    void utilizationHysteresisRequiresStrictlyBelowResetLevel() {
        var rule = new UtilizationRule(new UtilizationConfig("1", "h1", bd("85"), bd("3")));
        var snaps = List.of(
                snap("2026-09-01", "h1", "850", "1000", "50"), // 85.0% -> FIRES
                snap("2026-09-02", "h1", "860", "1000", "50"), // 86.0% -> suppressed
                snap("2026-09-03", "h1", "820", "1000", "50"), // 82.0% -> NOT strictly < 82
                snap("2026-09-04", "h1", "880", "1000", "50"), // 88.0% -> still suppressed
                snap("2026-09-05", "h1", "819", "1000", "50"), // 81.9% -> resets
                snap("2026-09-06", "h1", "850", "1000", "50")  // 85.0% -> FIRES AGAIN
        );

        var fired = snaps.stream().flatMap(s -> rule.evaluate(s).stream()).map(a -> a.day().toString()).toList();
        assertEquals(List.of("2026-09-01", "2026-09-06"), fired);
    }

    @Test
    void dailyGrowthFiresOncePerStreakAndResetsOnDateGap() {
        var rule = new DailyGrowthRule(new DailyGrowthConfig("2", "h1", bd("40"), 2));
        var snaps = List.of(
                snap("2026-09-01", "h1", "100", "1000", "50"),
                snap("2026-09-02", "h1", "140", "1000", "50"), // +40 (streak 1)
                snap("2026-09-03", "h1", "190", "1000", "50"), // +50 (streak 2) -> FIRES
                snap("2026-09-04", "h1", "240", "1000", "50"), // +50 (streak 3) -> suppressed
                snap("2026-09-06", "h1", "300", "1000", "50"), // date gap -> resets streak
                snap("2026-09-07", "h1", "340", "1000", "50"), // +40 (streak 1)
                snap("2026-09-08", "h1", "385", "1000", "50")  // +45 (streak 2) -> FIRES AGAIN
        );

        var fired = snaps.stream().flatMap(s -> rule.evaluate(s).stream()).map(a -> a.day().toString()).toList();
        assertEquals(List.of("2026-09-03", "2026-09-08"), fired);
    }

    @Test
    void daysToFullIgnoresNonPositiveGrowthAndHandlesNonTerminatingDivision() {
        var rule = new DaysToFullRule(new DaysToFullConfig("3", "h1", 3, bd("5")));
        var snaps = List.of(
                snap("2026-09-01", "h1", "900", "1000", "50"),
                snap("2026-09-02", "h1", "900", "1000", "50"), // 0
                snap("2026-09-03", "h1", "890", "1000", "50"), // -10
                snap("2026-09-04", "h1", "890", "1000", "50")  // avg < 0 -> no fire
        );

        var fired = snaps.stream().flatMap(s -> rule.evaluate(s).stream()).toList();
        assertEquals(List.of(), fired);
    }

    @Test
    void inodeDivergenceDoesNotFireOnDayOne() {
        var rule = new InodeDivergenceRule(new InodeDivergenceConfig("4", "h1", bd("25")));
        var snaps = List.of(
                snap("2026-09-01", "h1", "500", "1000", "80"), // gap=30, no prior day -> no fire
                snap("2026-09-02", "h1", "500", "1000", "70"), // gap=20 (< 25)
                snap("2026-09-03", "h1", "500", "1000", "75"), // gap=25 -> FIRES
                snap("2026-09-04", "h1", "500", "1000", "90")  // gap=40 -> suppressed
        );

        var fired = snaps.stream().flatMap(s -> rule.evaluate(s).stream()).map(a -> a.day().toString()).toList();
        assertEquals(List.of("2026-09-03"), fired);
    }

    @Test
    void alertsSortByDateThenNumericRuleId() {
        var snaps = Map.of("h1", List.of(snap("2026-09-01", "h1", "900", "1000", "50")));
        List<RuleEvaluator> rules = List.of(
                new UtilizationRule(new UtilizationConfig("10", "h1", bd("80"), bd("5"))),
                new UtilizationRule(new UtilizationConfig("2", "h1", bd("80"), bd("5")))
        );

        var ids = AlertsApp.evaluateAll(snaps, rules).stream().map(Alert::ruleId).toList();
        assertEquals(List.of("2", "10"), ids);
    }
    @Test
    void csvLoaderHandlesOutOfOrderDatesAndBlankLines() throws Exception {
        Path tempCsv = Files.createTempFile("disk_usage", ".csv");
        Files.writeString(tempCsv, """
            date,host,used_gb,total_gb,inode_pct
            2026-09-03,db-01,865,1000,66.5

            2026-09-01,db-01,740,1000,62.0
            2026-09-02,db-01,790,1000,64.0
            """);

        var byHost = AlertsApp.loadSnapshots(tempCsv);
        var days = byHost.get("db-01").stream().map(s -> s.day().toString()).toList();
        assertEquals(List.of("2026-09-01", "2026-09-02", "2026-09-03"), days);
        Files.deleteIfExists(tempCsv);
    }

    @Test
    void printsNothingWhenNoRulesFireOrHostMissing() {
        var snaps = Map.of("h1", List.of(snap("2026-09-01", "h1", "100", "1000", "20")));
        List<RuleEvaluator> rules = List.of(
                new UtilizationRule(new UtilizationConfig("1", "h1", bd("85"), bd("3"))),
                new UtilizationRule(new UtilizationConfig("2", "missing-host", bd("50"), bd("5")))
        );

        var alerts = AlertsApp.evaluateAll(snaps, rules);
        assertEquals("", AlertsApp.formatAlerts(alerts, false));
    }
    @Test
    void outputIsInvariantAcrossTwentyRandomRowShuffles() throws Exception {
        List<String> rows = List.of(
                "2026-09-01,db-prod-01,740,1000,62.0",
                "2026-09-02,db-prod-01,790,1000,64.0",
                "2026-09-03,db-prod-01,865,1000,66.5",
                "2026-09-04,db-prod-01,840,1000,67.0",
                "2026-09-05,db-prod-01,850,1000,68.0",
                "2026-09-06,db-prod-01,895,1000,70.0",
                "2026-09-01,app-node-02,310,500,78.5",
                "2026-09-02,app-node-02,320,500,80.0",
                "2026-09-03,app-node-02,330,500,82.0",
                "2026-09-04,app-node-02,375,500,85.0",
                "2026-09-05,app-node-02,420,500,88.0",
                "2026-09-06,app-node-02,300,500,80.0",
                "2026-09-07,app-node-02,305,500,84.0",
                "2026-09-08,app-node-02,310,500,89.0"
        );

        String expected = null;
        Random rng = new Random(42); // fixed seed for deterministic tests

        for (int i = 0; i < 20; i++) {
            List<String> shuffled = new ArrayList<>(rows);
            Collections.shuffle(shuffled, rng);

            Path tempCsv = Files.createTempFile("shuffled_", ".csv");
            Files.writeString(tempCsv, "date,host,used_gb,total_gb,inode_pct\n" + String.join("\n", shuffled));

            var snapshots = AlertsApp.loadSnapshots(tempCsv);
            List<RuleEvaluator> rules = List.of(
                    new UtilizationRule(new UtilizationConfig("1", "db-prod-01", bd("85"), bd("3"))),
                    new DailyGrowthRule(new DailyGrowthConfig("2", "app-node-02", bd("40"), 2)),
                    new DaysToFullRule(new DaysToFullConfig("3", "db-prod-01", 4, bd("5"))),
                    new InodeDivergenceRule(new InodeDivergenceConfig("4", "app-node-02", bd("25")))
            );

            String actual = AlertsApp.formatAlerts(AlertsApp.evaluateAll(snapshots, rules), false);
            Files.deleteIfExists(tempCsv);

            if (expected == null) {
                expected = actual;
            } else {
                assertEquals(expected, actual, "Mismatch on shuffle #" + i);
            }
        }
    }
    @Test
    void csvLoaderHandlesUtf8BomAndReorderedColumns() throws Exception {
        Path tempCsv = Files.createTempFile("bom_reordered_", ".csv");
        Files.writeString(tempCsv, "\uFEFFhost,inode_pct,total_gb,date,used_gb\n" +
                "db-01,62.0,1000,2026-09-01,740\n");

        var byHost = AlertsApp.loadSnapshots(tempCsv);
        var snap = byHost.get("db-01").get(0);
        assertEquals(LocalDate.parse("2026-09-01"), snap.day());
        assertEquals(bd("740"), snap.usedGb());
        Files.deleteIfExists(tempCsv);
    }
    @Test
    void jsonFormatterOutputsStructuredFields() throws Exception {
        var snaps = Map.of("h1", List.of(snap("2026-09-01", "h1", "900", "1000", "50")));
        List<RuleEvaluator> rules = List.of(
                new UtilizationRule(new UtilizationConfig("1", "h1", bd("85"), bd("3")))
        );

        String json = AlertsApp.formatJson(AlertsApp.evaluateAll(snaps, rules));
        assertTrue(json.contains("\"date\" : \"2026-09-01\""));
        assertTrue(json.contains("\"rule_id\" : \"1\""));
        assertTrue(json.contains("\"host\" : \"h1\""));
    }
    private static BigDecimal bd(String s) {
        return new BigDecimal(s);
    }
}