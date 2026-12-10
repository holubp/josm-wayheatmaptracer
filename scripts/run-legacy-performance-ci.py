#!/usr/bin/env python3
"""Run the public Legacy performance gate and, only if inconclusive, confirm once."""

from __future__ import annotations

import argparse
import importlib.util
import json
import math
from pathlib import Path
import subprocess
import sys


FORK_COUNT = 3
ORIGINAL = "legacy-v02"
IMMEDIATE = "legacy-immediate-v1"
PROTECTED = "legacy-protected-secant3-v1"
HASH_FIELDS = (
    "runnerClassSha256", "samplerClassSha256", "harnessClassSha256",
    "trackerClassSha256", "trackerPolicyClassSha256", "productionClassesSha256",
    "harnessClassesSha256", "runtimeDependenciesSha256",
)
RUNTIME_FIELDS = ("javaRuntimeVersion", "javaVmName")
ROW_FIELDS = (
    "fixtureSha256", "alternativesSha256", "geometrySha256", "profileCount",
    "supportedProfiles", "acceptedAlternativeCount", "warnings",
    "normalPolicyId", "trackerPolicyId", "trackerPolicyFallbackReason",
    "trackerNormalizationRasterPx", "nativeSourcePitchRasterPx",
)


def load_gate(candidate_policy):
    mode = "normal" if candidate_policy is None else "tracker"
    path = Path(__file__).with_name(f"legacy-{mode}-performance-gate.py")
    spec = importlib.util.spec_from_file_location(f"legacy_{mode}_gate", path)
    gate = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(gate)
    return gate


def benchmark_identity(summary, candidate_policy):
    """Bind the same production sources, policies, runtime and non-timing rows across JVMs."""
    tracker_mode = candidate_policy is not None
    expected = {
        "sourceKinds": ["VISIBLE_RENDERED", "MANAGED_NATIVE_Z15"],
        "comparison": "TRACKER_POLICY_V1" if tracker_mode else "NORMAL_POLICY_V1",
        "immediatePolicyId": PROTECTED if tracker_mode else IMMEDIATE,
        "candidatePolicyId": PROTECTED,
        "normalPolicyId": PROTECTED,
        "baselineTrackerPolicyId": ORIGINAL,
        "candidateTrackerPolicyId": candidate_policy if tracker_mode else ORIGINAL,
    }
    for field, value in expected.items():
        if summary.get(field) != value:
            raise ValueError(f"mismatched benchmark {field}")
    for field in ("productionClassesUnchanged", "runtimeUnchanged"):
        if summary.get(field) is not True:
            raise ValueError(f"{field} must be true")

    identity = {}
    for field in HASH_FIELDS:
        value = summary.get(field)
        if not isinstance(value, str) or any(
            len(part) != 64 or any(char not in "0123456789abcdef" for char in part)
            for part in value.split("/")
        ):
            raise ValueError(f"invalid {field}")
        identity[field] = value
    for field in RUNTIME_FIELDS:
        value = summary.get(field)
        if not isinstance(value, str) or not value.strip() or len(value) > 256:
            raise ValueError(f"invalid {field}")
        identity[field] = value

    # The standalone evaluator has checked every identity, pair, fixture, geometry
    # hash, support count, and quality flag. Compare the validated rows by key
    # because the harness alternates baseline/candidate order by fork and pair.
    rows = {}
    for row in summary["rows"]:
        policy = row["policy"]
        actual_normal = IMMEDIATE if policy == "IMMEDIATE_V1" else PROTECTED
        actual_tracker = policy if tracker_mode else ORIGINAL
        if (row.get("normalPolicyId") != actual_normal or row.get("trackerPolicyId") != actual_tracker
                or row.get("trackerPolicyFallbackReason") != ""):
            raise ValueError("actual benchmark policy or fallback changed")
        for field in ("trackerNormalizationRasterPx", "nativeSourcePitchRasterPx"):
            value = row[field]
            if field == "nativeSourcePitchRasterPx" and value is None and not tracker_mode:
                continue
            if (isinstance(value, bool) or not isinstance(value, (int, float))
                    or not math.isfinite(value) or value <= 0):
                raise ValueError(f"invalid {field}")
        key = (row["scene"], row["sourceKind"], policy, row["pair"])
        rows[key] = tuple(row[field] for field in ROW_FIELDS)
    return identity, rows


def require_same_identity(expected, actual):
    attributes, rows = expected
    other_attributes, other_rows = actual
    for field in attributes:
        if attributes[field] != other_attributes[field]:
            raise ValueError(f"{field} changed across JVMs")
    for key, values in rows.items():
        for field, value, other in zip(ROW_FIELDS, values, other_rows[key]):
            if value != other:
                scene, source, policy, pair = key
                raise ValueError(f"{field} changed across JVMs for {scene}/{source}/{policy} pair {pair}")


def write_report(path, report):
    path.write_text(json.dumps(report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    print(f"Legacy performance: {report['status']} ({path})", flush=True)


def run_round(directory, gate, candidate_policy):
    directory.mkdir(parents=True, exist_ok=False)
    fork_dirs = [directory / f"fork-{fork}" for fork in range(FORK_COUNT)]
    return_codes = []
    with (directory / "invocations.txt").open("x", encoding="utf-8") as log:
        for fork, output in enumerate(fork_dirs):
            command = [
                "sh", "gradlew", "legacyNormalPerformance",
                f"-PlegacyNormalPerformanceFork={fork}", f"-PlegacyNormalPerformanceOutput={output}",
                "--console=plain",
            ]
            if candidate_policy is not None:
                command.append(f"-PlegacyTrackerPerformancePolicy={candidate_policy}")
            try:
                code = subprocess.run(command, check=False).returncode
            except OSError as exc:
                print(f"Cannot launch fork {fork}: {exc}", file=sys.stderr)
                code = 127
            return_codes.append(code)
            log.write(f"fork={fork} exit={code}\n")
            log.flush()

    identity = None
    summaries = []
    if any(return_codes):
        report = {"schemaVersion": 1, "status": "FORK_FAILED", "error": "At least one fork exited unsuccessfully"}
    else:
        try:
            for fork_dir in fork_dirs:
                if (fork_dir / "observations.csv").stat().st_size == 0:
                    raise ValueError(f"empty observations.csv in {fork_dir.name}")
                summaries.append(json.loads((fork_dir / "summary.json").read_text(encoding="utf-8")))
            if candidate_policy is None:
                report = gate.evaluate_forks(summaries)
            else:
                report = gate.evaluate_forks(summaries, candidate_policy)
            identities = [benchmark_identity(summary, candidate_policy) for summary in summaries]
            for other in identities[1:]:
                require_same_identity(identities[0], other)
            identity = identities[0]
        except (OSError, ValueError, OverflowError, KeyError) as exc:
            report = {"schemaVersion": 1, "status": "INVALID_INPUT", "error": str(exc)}
    report["forkExitCodes"] = return_codes
    write_report(directory / "gate-report.json", report)
    return report, identity, summaries


def confirmed_decision(initial, confirmation, summaries, paired_timing_report):
    first_breaches = set(initial["isolatedBreachGroups"])
    second_breaches = set(confirmation["isolatedBreachGroups"] + confirmation["blockedGroups"])
    repeated = sorted(first_breaches & second_breaches)
    pooled = {}
    if not confirmation["blockedGroups"]:
        for group in repeated:
            pairs = [
                pair
                for summary in summaries
                for pair in summary["pairedTimingSummary"][group]["rawPairs"]
            ]
            pooled[group] = paired_timing_report(pairs)
    pooled_blocked = [group for group, timing in pooled.items() if timing["breach"]]
    report = {
        "repeatedBreachGroups": repeated,
        "pooledGroups": pooled,
        "pooledBlockedGroups": pooled_blocked,
    }
    if confirmation["blockedGroups"] or pooled_blocked:
        return {**report, "status": "BLOCKED"}
    detail = (
        "Repeated isolated breaches passed the pooled 120-pair gate."
        if repeated else "Isolated breaches did not recur in the same scene/source."
    )
    return {
        **report,
        "status": "QUALIFIED_WITH_WARNING",
        "warning": f"{detail} Both rounds are preserved in the performance artifact.",
    }


def qualify(output, candidate_policy):
    normal_gate = load_gate(None)
    gate = normal_gate if candidate_policy is None else load_gate(candidate_policy)
    initial, initial_identity, initial_summaries = run_round(output, gate, candidate_policy)
    report = {
        "schemaVersion": 1,
        "status": initial["status"],
        "initialReport": "gate-report.json",
        "initialStatus": initial["status"],
    }
    if "error" in initial:
        report["error"] = initial["error"]
    if initial["status"] == "INCONCLUSIVE":
        confirmation, confirmation_identity, confirmation_summaries = run_round(
            output / "confirmation", gate, candidate_policy,
        )
        report.update(
            confirmationReport="confirmation/gate-report.json",
            confirmationStatus=confirmation["status"],
        )
        if confirmation_identity is None:
            report.update(status=confirmation["status"], error=confirmation["error"])
        else:
            try:
                require_same_identity(initial_identity, confirmation_identity)
            except ValueError as exc:
                report.update(status="INVALID_INPUT", error=str(exc))
            else:
                report.update(confirmed_decision(
                    initial, confirmation, initial_summaries + confirmation_summaries,
                    normal_gate.paired_timing_report,
                ))

    write_report(output / "qualification-report.json", report)
    if report["status"] == "QUALIFIED_WITH_WARNING":
        print(f"::warning title=Legacy performance confirmation::{report['warning']}", flush=True)
    if "error" in report:
        print(report["error"], file=sys.stderr)
    return {"PASS": 0, "QUALIFIED_WITH_WARNING": 0, "BLOCKED": 1}.get(report["status"], 2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=Path, required=True, help="new directory for both rounds and receipts")
    parser.add_argument("--candidate-policy", help="explicit candidate tracker policy for tracker comparison")
    args = parser.parse_args()
    return qualify(args.output_dir.absolute(), args.candidate_policy)


if __name__ == "__main__":
    raise SystemExit(main())
