package com.monitor;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.monitor.Models.Alert;
import com.monitor.Models.RuleConfig;
import com.monitor.Models.Snapshot;
import com.monitor.RuleEvaluators.RuleEvaluator;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;

public final class AlertsApp {

    public static Map<String, List<Snapshot>> loadSnapshots(Path csvPath) throws IOException {
        Map<String, TreeMap<LocalDate, Snapshot>> byHost = new HashMap<>();

        try (BufferedReader reader = Files.newBufferedReader(csvPath)) {
            String header = reader.readLine();
            if (header == null) {
                return Map.of();
            }
            // Strip UTF-8 BOM if present (common in Windows/Excel CSVs)
            if (header.startsWith("\uFEFF")) {
                header = header.substring(1);
            }

            String[] cols = header.split(",", -1);
            Map<String, Integer> idx = new HashMap<>();
            for (int i = 0; i < cols.length; i++) {
                idx.put(cols[i].trim(), i);
            }

            List<String> required = List.of("date", "host", "used_gb", "total_gb", "inode_pct");
            for (String col : required) {
                if (!idx.containsKey(col)) {
                    throw new IllegalArgumentException("Missing required CSV column: " + col);
                }
            }

            String line;
            int lineNo = 1;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isBlank()) continue;

                String[] parts = line.split(",", -1);
                if (parts.length < required.size()) {
                    throw new IllegalArgumentException("Malformed CSV at line " + lineNo);
                }

                LocalDate day = LocalDate.parse(parts[idx.get("date")].trim());
                String host = parts[idx.get("host")].trim();
                BigDecimal usedGb = new BigDecimal(parts[idx.get("used_gb")].trim());
                BigDecimal totalGb = new BigDecimal(parts[idx.get("total_gb")].trim());
                BigDecimal inodePct = new BigDecimal(parts[idx.get("inode_pct")].trim());

                if (totalGb.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new IllegalArgumentException("Invalid total_gb at line " + lineNo);
                }
                if (usedGb.compareTo(totalGb) > 0) {
                    System.err.printf("WARN line %d: used_gb (%s) exceeds total_gb (%s) for %s on %s%n",
                            lineNo, usedGb, totalGb, host, day);
                }

                TreeMap<LocalDate, Snapshot> hostMap = byHost.computeIfAbsent(host, k -> new TreeMap<>());
                if (hostMap.containsKey(day)) {
                    System.err.printf("WARN line %d: duplicate snapshot for %s on %s (using latest row)%n",
                            lineNo, host, day);
                }
                hostMap.put(day, new Snapshot(day, host, usedGb, totalGb, inodePct));
            }
        }

        Map<String, List<Snapshot>> result = new HashMap<>();
        byHost.forEach((host, map) -> result.put(host, List.copyOf(map.values())));
        return result;
    }

    public static List<RuleEvaluator> loadRules(Path jsonPath) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        List<RuleConfig> configs = mapper.readValue(
                jsonPath.toFile(), new TypeReference<>() {}
        );
        return configs.stream().map(RuleEvaluators::create).toList();
    }

    public static List<Alert> evaluateAll(
            Map<String, List<Snapshot>> snapshotsByHost,
            List<RuleEvaluator> evaluators
    ) {
        List<Alert> alerts = new ArrayList<>();
        for (RuleEvaluator evaluator : evaluators) {
            List<Snapshot> hostSnaps = snapshotsByHost.getOrDefault(evaluator.host(), List.of());
            for (Snapshot snap : hostSnaps) {
                evaluator.evaluate(snap).ifPresent(alerts::add);
            }
        }

        alerts.sort(Comparator
                .comparing(Alert::day)
                .thenComparingLong(a -> parseNumericIdOrMax(a.ruleId()))
                .thenComparing(Alert::ruleId));
        return alerts;
    }

    private static long parseNumericIdOrMax(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    public static String formatAlerts(List<Alert> alerts, boolean explain) {
        if (alerts.isEmpty()) return "";

        int maxIdLen = alerts.stream().mapToInt(a -> a.ruleId().length()).max().orElse(1);
        int maxHostLen = alerts.stream().mapToInt(a -> a.host().length()).max().orElse(1);

        String format = "%s  %-" + maxIdLen + "s  %-" + maxHostLen + "s  %s";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < alerts.size(); i++) {
            Alert a = alerts.get(i);
            if (i > 0) sb.append(System.lineSeparator());
            sb.append(String.format(format, a.day(), a.ruleId(), a.host(), a.message()));
            if (explain) {
                sb.append("  [").append(a.explanation()).append("]");
            }
        }
        return sb.toString();
    }

    public static String formatJson(List<Alert> alerts) throws IOException {
        var payload = alerts.stream().map(a -> {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("date", a.day().toString());
            row.put("rule_id", a.ruleId());
            row.put("host", a.host());
            row.put("message", a.message());
            row.put("explanation", a.explanation());
            return row;
        }).toList();
        return new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(payload);
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            printUsageAndExit();
        }
        String mode = (args.length == 3) ? args[2] : "";
        if (!mode.isEmpty() && !mode.equals("--explain") && !mode.equals("--json")) {
            printUsageAndExit();
        }

        Map<String, List<Snapshot>> snapshots = loadSnapshots(Path.of(args[0]));
        List<RuleEvaluator> evaluators = loadRules(Path.of(args[1]));
        List<Alert> alerts = evaluateAll(snapshots, evaluators);

        if (mode.equals("--json")) {
            System.out.println(formatJson(alerts));
        } else {
            String output = formatAlerts(alerts, mode.equals("--explain"));
            if (!output.isEmpty()) {
                System.out.println(output);
            }
        }
    }

    private static void printUsageAndExit() {
        System.err.println("Usage: mvn -q compile exec:java \"-Dexec.args=<disk_usage.csv> <rules.json> [--explain|--json]\"");
        System.exit(1);
    }

}