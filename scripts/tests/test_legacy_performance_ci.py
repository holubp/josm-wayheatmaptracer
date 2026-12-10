"""Exercise both CI gate paths with real raw-evidence validators and a test JVM launcher."""
import json
import os
from pathlib import Path
import subprocess
import sys

import pytest

from test_legacy_normal_performance_gate import forks


SCRIPT = Path(__file__).resolve().parents[1] / "run-legacy-performance-ci.py"
TRACKER = "native-reciprocal-support-paired-chord-v4"
ORIGINAL = "legacy-v02"
IMMEDIATE = "legacy-immediate-v1"
PROTECTED = "legacy-protected-secant3-v1"
RECURRENT = "STRAIGHT/MANAGED"
OTHER = "PARALLEL_STRANDS/VISIBLE"

# Stand in for the expensive Gradle/Java launch. The runner must still invoke
# the requested task and policy, assign the fork and output, and gate its raw data.
FAKE_JVM = """
import json
from pathlib import Path
import shutil
import sys

task, fork_arg, output_arg, *options = sys.argv[1:]
assert task == "legacyNormalPerformance"
assert options[0] == "--console=plain"
fork = fork_arg.removeprefix("-PlegacyNormalPerformanceFork=")
output = Path(output_arg.removeprefix("-PlegacyNormalPerformanceOutput="))
assert output.name == "fork-" + fork
round_name = output.parent.name
with open("calls.jsonl", "a") as log:
    log.write(json.dumps([round_name, fork, options[1:]]) + "\\n")
fixture = Path("fixtures", round_name, fork)
output.mkdir()
shutil.copyfile(fixture / "summary.json", output / "summary.json")
(output / "observations.csv").write_text("raw evidence\\n")
raise SystemExit(7 if (fixture / "failed").exists() else 0)
"""


def make_round(policy, breaches=(), *, spikes_per_breached_fork=2,
               baseline_by_fork=(40_000_000,) * 3, spike_overhead=24_190_000):
    evidence = forks()
    for summary in evidence:
        tracker = policy is not None
        summary.update(
            sourceKinds=["VISIBLE_RENDERED", "MANAGED_NATIVE_Z15"],
            comparison="TRACKER_POLICY_V1" if tracker else "NORMAL_POLICY_V1",
            immediatePolicyId=PROTECTED if tracker else IMMEDIATE,
            candidatePolicyId=PROTECTED, normalPolicyId=PROTECTED,
            baselineTrackerPolicyId=ORIGINAL, candidateTrackerPolicyId=policy or ORIGINAL,
            trackerClassSha256="3" * 64, trackerPolicyClassSha256="4" * 64,
            productionClassesSha256="6" * 64, productionClassesUnchanged=True,
            harnessClassesSha256="8" * 64, runtimeDependenciesSha256="9" * 64,
            runtimeUnchanged=True, javaRuntimeVersion="17.0-test", javaVmName="test VM",
        )
        for group, timing in summary["pairedTimingSummary"].items():
            for pair in timing["rawPairs"]:
                baseline = baseline_by_fork[summary["fork"]]
                spike = (summary["fork"], group) in breaches and pair["pair"] < spikes_per_breached_fork
                pair["baselineNs"] = baseline
                pair["candidateNs"] = baseline + (spike_overhead if spike else 1_000_000)
        for row in summary["rows"]:
            baseline = row["policy"] == "IMMEDIATE_V1"
            group = f'{row["scene"]}/{row["sourceKind"]}'
            pair = summary["pairedTimingSummary"][group]["rawPairs"][row["pair"]]
            row.update(
                elapsedNanos=pair["baselineNs" if baseline else "candidateNs"],
                trackerPolicyId=ORIGINAL if baseline else policy or ORIGINAL,
                normalPolicyId=IMMEDIATE if not tracker and baseline else PROTECTED,
                trackerNormalizationRasterPx=6.0, nativeSourcePitchRasterPx=24.0,
                trackerPolicyFallbackReason="",
            )
            if tracker:
                row["policy"] = row["trackerPolicyId"]
    return evidence


def run_ci(tmp_path, policy, initial, confirmation=(), *, failed=None):
    (tmp_path / "fake-jvm.py").write_text(FAKE_JVM)
    (tmp_path / "gradlew").write_text('exec "$TEST_PYTHON" "$PWD/fake-jvm.py" "$@"\n')
    for round_name, summaries in (("evidence", initial), ("confirmation", confirmation)):
        for fork, summary in enumerate(summaries):
            fixture = tmp_path / "fixtures" / round_name / str(fork)
            fixture.mkdir(parents=True)
            content = summary if isinstance(summary, str) else json.dumps(summary)
            (fixture / "summary.json").write_text(content)
            if (round_name, fork) == failed:
                (fixture / "failed").touch()
    evidence = tmp_path / "evidence"
    command = [sys.executable, str(SCRIPT), "--output-dir", str(evidence)]
    if policy is not None:
        command.extend(["--candidate-policy", policy])
    process = subprocess.run(
        command, cwd=tmp_path, env={**os.environ, "TEST_PYTHON": sys.executable},
        capture_output=True, text=True, check=False,
    )
    receipt = evidence / "qualification-report.json"
    assert receipt.is_file(), process.stdout + process.stderr
    calls = [json.loads(line) for line in (tmp_path / "calls.jsonl").read_text().splitlines()]
    assert calls[:3] == [["evidence", str(fork), [f"-PlegacyTrackerPerformancePolicy={policy}"]
                         if policy is not None else []] for fork in range(3)]
    if len(calls) > 3:
        assert calls[3:] == [["confirmation", str(fork), calls[0][2]] for fork in range(3)]
    return process, json.loads(receipt.read_text()), evidence


@pytest.mark.parametrize("policy", [None, TRACKER])
@pytest.mark.parametrize("second_breaches", [(), ((0, OTHER),)])
def test_two_rounds_preserve_non_reproducing_spikes_and_warn(tmp_path, policy, second_breaches):
    initial = make_round(policy, ((0, RECURRENT),))
    confirmation = make_round(policy, second_breaches)
    result, report, evidence = run_ci(tmp_path, policy, initial, confirmation)
    assert result.returncode == 0, result.stderr
    assert report["status"] == "QUALIFIED_WITH_WARNING"
    assert "::warning" in result.stdout
    assert report["repeatedBreachGroups"] == []
    first_report = json.loads((evidence / "gate-report.json").read_text())
    assert first_report["status"] == "INCONCLUSIVE"
    assert first_report["isolatedBreachGroups"] == [RECURRENT]
    timing = first_report["groups"][RECURRENT]["forks"]
    assert [fork["p95OverheadNs"] for fork in timing] == [24_190_000, 1_000_000, 1_000_000]
    assert [fork["p95LimitNs"] for fork in timing] == [10_000_000] * 3
    second_report = json.loads((evidence / "confirmation" / "gate-report.json").read_text())
    assert second_report["isolatedBreachGroups"] == ([OTHER] if second_breaches else [])
    for directory, expected in ((evidence, initial), (evidence / "confirmation", confirmation)):
        for fork, summary in enumerate(expected):
            raw = directory / f"fork-{fork}"
            assert (raw / "summary.json").read_text() == json.dumps(summary)
            assert (raw / "observations.csv").read_text() == "raw evidence\n"


@pytest.mark.parametrize("policy", [None, TRACKER])
@pytest.mark.parametrize("second_spikes,exit_code,pooled_p95,status", [
    (3, 0, 1_000_000, "QUALIFIED_WITH_WARNING"),
    (4, 1, 24_190_000, "BLOCKED"),
])
def test_repeated_isolated_group_uses_all_120_raw_pairs(tmp_path, policy, second_spikes, exit_code, pooled_p95, status):
    initial = make_round(policy, ((0, RECURRENT),), spikes_per_breached_fork=3)
    confirmation = make_round(policy, ((1, RECURRENT),), spikes_per_breached_fork=second_spikes)
    result, report, evidence = run_ci(tmp_path, policy, initial, confirmation)
    assert result.returncode == exit_code, result.stdout + result.stderr
    assert report["status"] == status
    assert report["repeatedBreachGroups"] == [RECURRENT]
    assert report["pooledBlockedGroups"] == ([RECURRENT] if exit_code else [])
    assert report["pooledGroups"] == {
        RECURRENT: {
            "pairedCount": 120,
            "medianBaselineNs": 40_000_000, "p95BaselineNs": 40_000_000,
            "medianOverheadNs": 1_000_000, "p95OverheadNs": pooled_p95,
            "medianLimitNs": 5_000_000, "p95LimitNs": 10_000_000,
            "breach": exit_code == 1,
        },
    }
    assert (evidence / "confirmation" / "gate-report.json").is_file()
    assert ("::warning" in result.stdout) == (exit_code == 0)


def test_repeated_group_uses_pooled_baseline_for_adaptive_limits(tmp_path):
    initial = make_round(None, ((0, RECURRENT),), spikes_per_breached_fork=4,
                         baseline_by_fork=(40_000_000, 100_000_000, 100_000_000), spike_overhead=19_000_000)
    confirmation = make_round(None, ((1, RECURRENT),), spikes_per_breached_fork=4,
                              baseline_by_fork=(100_000_000, 40_000_000, 100_000_000), spike_overhead=19_000_000)
    result, report, _ = run_ci(tmp_path, None, initial, confirmation)
    assert result.returncode == 0, result.stdout + result.stderr
    assert report["status"] == "QUALIFIED_WITH_WARNING"
    timing = report["pooledGroups"][RECURRENT]
    assert timing["medianBaselineNs"] == timing["p95BaselineNs"] == 100_000_000
    assert timing["medianLimitNs"] == 10_000_000
    assert timing["p95LimitNs"] == 20_000_000
    assert timing["p95OverheadNs"] == 19_000_000
    assert not timing["breach"]


@pytest.mark.parametrize("policy", [None, TRACKER])
def test_new_hard_block_takes_precedence_over_a_poolable_repeated_group(tmp_path, policy):
    initial = make_round(policy, ((0, RECURRENT),))
    confirmation = make_round(policy, ((1, RECURRENT), (0, OTHER), (2, OTHER)))
    result, report, evidence = run_ci(tmp_path, policy, initial, confirmation)
    assert result.returncode == 1
    assert report["status"] == "BLOCKED"
    assert report["repeatedBreachGroups"] == [RECURRENT]
    assert report["pooledGroups"] == {}
    second = json.loads((evidence / "confirmation" / "gate-report.json").read_text())
    assert second["blockedGroups"] == [OTHER]
    assert "::warning" not in result.stdout


@pytest.mark.parametrize("policy", [None, TRACKER])
@pytest.mark.parametrize("first,breaches,exit_code,status", [
    ("valid", (), 0, "PASS"),
    ("valid", ((0, RECURRENT), (1, RECURRENT)), 1, "BLOCKED"),
    ("broken", ((0, RECURRENT),), 2, "INVALID_INPUT"),
    ("fork_failed", ((0, RECURRENT),), 2, "FORK_FAILED"),
])
def test_only_valid_initial_inconclusive_results_trigger_confirmation(tmp_path, policy, first, breaches, exit_code, status):
    initial = make_round(policy, breaches)
    if first == "broken":
        initial[1] = "[broken"
    failure = ("evidence", 2) if first == "fork_failed" else None
    result, report, evidence = run_ci(tmp_path, policy, initial, failed=failure)
    assert result.returncode == exit_code
    assert report["status"] == status
    assert not (evidence / "confirmation").exists()
    assert (evidence / "gate-report.json").is_file()
    assert (evidence / "fork-2" / "observations.csv").is_file()


@pytest.mark.parametrize("policy", [None, TRACKER])
@pytest.mark.parametrize("change,status", [
    ("broken", "INVALID_INPUT"),
    ("fork_failed", "FORK_FAILED"),
    ("runtime", "INVALID_INPUT"),
    ("dependency", "INVALID_INPUT"),
    ("geometry", "INVALID_INPUT"),
    ("fixture", "INVALID_INPUT"),
    ("policy", "INVALID_INPUT"),
    ("sampling", "INVALID_INPUT"),
])
def test_confirmation_cannot_pass_with_failed_broken_or_different_evidence(tmp_path, policy, change, status):
    initial = make_round(policy, ((0, RECURRENT),))
    confirmation = make_round(policy)
    if change == "broken":
        confirmation[1] = "[broken"
    fields = {
        "runtime": ("javaRuntimeVersion", "17.0-other"),
        "dependency": ("runtimeDependenciesSha256", "8" * 64),
        "policy": ("candidateTrackerPolicyId", "different-tracker-v1"),
    }
    row_fields = {
        "geometry": ("geometrySha256", "5" * 64),
        "fixture": ("fixtureSha256", "6" * 64),
        "sampling": ("nativeSourcePitchRasterPx", 25.0),
    }
    for summary in confirmation:
        if change in fields:
            field, value = fields[change]
            summary[field] = value
        if change in row_fields:
            field, value = row_fields[change]
            for row in summary["rows"]:
                if (row["scene"], row["sourceKind"]) == ("STRAIGHT", "MANAGED"):
                    row[field] = value
    failed = ("confirmation", 1) if change == "fork_failed" else None
    result, report, evidence = run_ci(tmp_path, policy, initial, confirmation, failed=failed)
    assert result.returncode == 2, result.stderr
    assert report["status"] == status
    assert (evidence / "gate-report.json").is_file()
    assert (evidence / "confirmation" / "gate-report.json").is_file()
    assert (evidence / "confirmation" / "fork-2" / "observations.csv").is_file()
