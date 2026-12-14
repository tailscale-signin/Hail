# Reproducible Hail performance evidence

`scripts/hail-performance-baseline.py` captures device identity and readable counters, then compares explicitly matched cold/warm operations from exported Hail JSONL. This is tooling for RD039. **No physical ASUS performance, idle-wakeup, or power result is supplied with this change.**

The Python 3 standard library is sufficient. `capture` also requires an already authorized `adb` connection. Its command allowlist contains read-only `getprop`, `settings get global boot_count`, `getconf CLK_TCK`, specific `/proc` reads, Hail `pidof`, and Hail package/process `dumpsys` queries. The operator performs each Hail action. App state, app-ops, battery counters and device configuration are not changed by the tool.

## Capture a trial

Use the exact candidate APK that was installed and its full build commit. Record installation provenance separately: the script hashes the local artifact and reads the installed package version, but does not claim that those two binaries have been cryptographically matched.

```sh
python3 scripts/hail-performance-baseline.py capture \
  --serial DEVICE_SERIAL --device-label asus-test-handset \
  --package com.aistra.hail.debug \
  --apk /absolute/path/candidate.apk \
  --candidate-commit FULL_40_CHARACTER_COMMIT \
  --helper-protocol 11 --samples 20 --interval 1 \
  --output measurements/cold-01-capture.json
```

Replace the example protocol with the helper protocol shown by the candidate's diagnostic export. It is stored as a declaration and compared with `firewall.helper.observedProtocol` from that export. The observed protocol belongs to the export snapshot, rather than a new per-operation helper probe.

Run the named action manually during the capture window, then export Hail's decision log. Use Verbose recording when comparing instrumented calls or mutation waits. Summaries can retain completed operation duration even when verbose history has rotated, but rotated/missing details cannot establish full call or wait totals. Keep the phone's firmware, backend, Android user, selected apps, starting freeze state, network scope, thermal conditions and screen configuration consistent. Describe those conditions in the scenario name and the trial record.

CPU sampling retains only a PID whose command line identifies Hail's selected main process before and after the reads. PID changes, restart counters, denied `/proc` access and unavailable clock-tick conversion yield `UNAVAILABLE`. CPU deltas cover the complete capture window, including sampling overhead; they are not isolated operation CPU costs. Memory fields are kept only when the source provides recognizable values. Process context switches remain labeled as context switches. Idle wakeups, total Binder transactions and power remain `NOT_RUN` because this tool does not measure them.

## Define cold and warm precisely

For example, a cold trial may mean the first manually started Hail process after a chosen idle period. A warm trial may mean the same process after inventory has been loaded. Restore the same starting app state manually before each measured freeze. A repeated freeze of already frozen apps performs different work and is rejected as a match to a freeze that changes those apps.

Record the planned app-key set in a local UTF-8 file, one key per line, using Hail's `package` or `user:package` form. Hash it without publishing the package list:

```sh
python3 scripts/hail-performance-baseline.py hash-targets measurements/planned-targets.txt
```

The tool prints its target count and a hash of the sorted, unique, newline-terminated set. This hash describes the operator's planned set; it is not proof of installation or a new privileged inventory. `requestedTargets` is taken separately from the operation's terminal summary, never reconstructed by adding retry or route batches.

Create a manifest with exact operation IDs from the exports. Paths are relative to the manifest:

```json
{
  "schema": 1,
  "coldDefinition": "First manually started process after the documented idle period",
  "warmDefinition": "Same process, loaded inventory, identical thawed starting app set",
  "trials": [
    {
      "id": "cold-01",
      "pair": "01",
      "condition": "cold",
      "scenario": "installed-targets-thawed-all-covered-network-scope",
      "log": "cold-01.jsonl",
      "capture": "cold-01-capture.json",
      "operation": "EXACT_OPERATION_ID",
      "targetSetSha256": "REPLACE_WITH_HASH_TARGETS_OUTPUT"
    },
    {
      "id": "warm-01",
      "pair": "01",
      "condition": "warm",
      "scenario": "installed-targets-thawed-all-covered-network-scope",
      "log": "warm-01.jsonl",
      "capture": "warm-01-capture.json",
      "operation": "EXACT_OTHER_OPERATION_ID",
      "targetSetSha256": "REPLACE_WITH_THE_SAME_TARGET_SET_HASH"
    }
  ]
}
```

```sh
python3 scripts/hail-performance-baseline.py analyze \
  --manifest measurements/trials.json --output measurements/comparison.json
python3 -m unittest discover -s scripts -p 'test_hail_performance_baseline.py'
```

## Read the report

| Evidence | Report interpretation |
| --- | --- |
| Operation duration | Terminal `elapsedMs`, with p50/p95 for matched trials. This is trace lifetime; for launch traces it can include bounded observation waiting and is not app UI-ready time. |
| Launch dispatch | A separate retained `launch_dispatched` event supplies dispatch latency when available. Foreground observation does not prove rendered content. |
| Mutation lock wait | Sum of instrumented `mutation_started.lockWaitMs` values. Missing/rotated details yield a lower bound excluded from aggregate complete-wait percentiles. |
| Queue wait | Only explicit per-operation `queueWaitMs` fields qualify. Global diagnostic-writer queue statistics are not substituted. |
| Instrumented calls | Event counts by named step, such as `android_call`, `bulk_write`, `inventory` and `readback`. These are not total Binder transactions. Incomplete detail coverage is labeled `LOWER_BOUND`. |
| CPU and memory | Confirmed Hail main-process capture-window measurements where readable. Missing values stay unavailable rather than becoming zero. |
| Idle wakeups and power | `NOT_RUN` until a separate suitable device experiment provides that evidence. |

Only trials with matching candidate APK hash, operation build commit/version/code, device/firmware/boot, observed helper protocol, action/source/backend, requested count, declared target-set hash, scenario and result counts form a pair. A partial operation is not compared with a successful operation. Mixed-build exports, malformed JSONL, missing terminal summaries, missing commit identity and incompatible boot/protocol evidence are rejected from matched timing aggregates. A rejected trial retains its readable evidence and reasons.

Percentiles use linear interpolation at rank `(n − 1) × p`. Sample counts are included for each metric; a p95 from a small sample is a descriptive estimate with little tail coverage. `NOT_RUN` means the report contains no qualifying matched pairs, not that Hail used zero time or power. The included Python tests use synthetic evidence fixtures and do not qualify a physical device.
