"""Strictly classify a single migration instrumentation attempt.

Exit 0 only for the exact completed method and successful host transport.
Exit 10 only for a corroborated, pre-test Android instrumentation-host crash.
Exit 1 for all other outcomes (including assertion failures and uncertainty).
"""
import argparse
from pathlib import Path

TEST_CLASS = "com.aistra.hail.utils.FirewallHelperMigrationTest"

def classify(output, log, method, marker, transport_ok):
    bundle, started, completed = {}, [], []
    finished = False
    for line in output.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if sep:
                bundle[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            try:
                code = int(line.split(": ", 1)[1])
            except ValueError:
                return 1
            entry = (bundle.get("class"), bundle.get("test"))
            (started if code == 1 else completed).append((*entry, code))
            bundle.clear()
        elif line == "INSTRUMENTATION_CODE: -1":
            finished = True
    if (transport_ok and finished
            and started == [(TEST_CLASS, method, 1)]
            and completed == [(TEST_CLASS, method, 0)]
            and "OK (1 test)" in output.splitlines()):
        return 0

    # Never retry a test that began, even if its result was lost. A marker
    # scopes evidence to this attempt; old crash logs cannot authorize retry.
    after = log.rpartition(marker)
    if not after[1] or started or completed or "INSTRUMENTATION_STATUS:" in output:
        return 1
    fresh = after[2]
    if "TestRunner: started:" in fresh or "TestRunner: run started:" in fresh:
        return 1
    if ("Crash of app com.aistra.hail.debug running instrumentation" in fresh
            and "startProcessLocked processName:com.aistra.hail.debug with non-zero startSeq" in fresh):
        return 10
    return 1

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("log", type=Path)
    parser.add_argument("method")
    parser.add_argument("marker")
    parser.add_argument("transport_rc", type=int)
    args = parser.parse_args()
    return classify(args.output.read_text(errors="replace"),
                    args.log.read_text(errors="replace"),
                    args.method, args.marker, args.transport_rc == 0)

if __name__ == "__main__":
    raise SystemExit(main())
