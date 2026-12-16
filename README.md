# Server Disk Capacity Monitor

A Java 17 command-line tool that evaluates daily disk and inode capacity rules across servers, printing alerts ordered by date and rule ID.

## Prerequisites & How to Run

- **Requirements:** Java 17+ and Maven 3.8+ (dependencies: `jackson-databind`, `junit-jupiter` — downloaded automatically by Maven).
- **Run test suite (10 JUnit 5 tests):**
  ```bash
  mvn test
  ```
- **Run CLI (standard required output):**
    - *Windows PowerShell:*
      ```powershell
      mvn -q compile exec:java "-Dexec.args=sample_data/disk_usage.csv sample_data/rules.json"
      ```
    - *macOS / Linux / CMD:*
      ```bash
      mvn -q compile exec:java -Dexec.args="sample_data/disk_usage.csv sample_data/rules.json"
      ```
- **Optional flags (default `stdout` remains unchanged):**
    - `--explain`: appends the exact calculation trace to each alert for live debugging.
    - `--json`: prints structured JSON output for downstream alerting pipelines.

## Key Engineering & Verification Choices

- **Exact Arithmetic (`BigDecimal` + `MathContext.DECIMAL128`):** Prevents floating-point boundary drift (e.g., `84.9999%` vs `85%`) and `ArithmeticException` on non-terminating divisions (e.g., `100 / 300`).
- **Isolated State Machines:** Each rule type (`utilization_pct`, `daily_growth_gb`, `days_to_full`, `inode_divergence`) is an independent stateful evaluator backed by Java 17 `record`s and a `sealed interface` with polymorphic Jackson deserialization.
- **Defensive CSV Parsing:** Strips UTF-8 BOM (`\uFEFF`), maps columns by header name (survives reordered columns), sorts out-of-order rows per host via `TreeMap<LocalDate, Snapshot>`, and logs anomalies (duplicates or `used_gb > total_gb`) to `stderr` without polluting `stdout`.
- **Property-Based & Edge-Case Testing:** Covers strictly-below hysteresis reset, date-gap streak resets, Day-1 `inode_divergence` suppression, non-positive growth, numeric rule ID sorting (`"2"` before `"10"`), UTF-8 BOM/reordered columns, and a **20-iteration random row-shuffle invariance test**.

## How I Used the AI Assistant (Prompts in Brief)

1. *"Analyze the Disk Capacity Monitor spec and design a minimal, production-grade Java 17 + Maven architecture with isolated rule evaluators and edge-case tests."*
2. *"Add real-world CSV defenses (UTF-8 BOM, header-based mapping, stderr warnings), an order-invariance shuffle test, and optional `--explain` and `--json` flags."*
3. *"Debug compilation and PowerShell Maven execution errors during local testing."*

## What the Assistant Got Wrong & What I Changed

1. **Missing Static Imports & Generic Typo:** Generated `RuleEvaluators.java` without `import static` for `MC` and `fmtNum` (12 compile errors) and had a truncated generic type (`List>`) in `formatJson`. Fixed imports and switched to `var` type inference.
2. **PowerShell Argument Splitting:** Suggested `-Dexec.args="..."`, which PowerShell splits at the dot and fails with a Maven lifecycle error. Updated CLI usage to quote the entire flag (`"-Dexec.args=..."`).
3. **Date-Gap Handling in `inode_divergence`:** Initial logic only tracked `prevBelow` without verifying consecutive calendar days. Added `ChronoUnit.DAYS.between(...) == 1` so missing days cannot trigger false divergence alerts.