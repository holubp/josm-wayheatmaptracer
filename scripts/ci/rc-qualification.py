#!/usr/bin/env python3
"""Balance public RC tests and verify release package provenance."""

import argparse
from collections import Counter
import importlib.util
import json
from pathlib import Path
import os
import re
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("validation", ROOT / "scripts/run-validation.py")
assert SPEC and SPEC.loader
validation = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(validation)

SHARDS = 4
BASENAME = "wayheatmaptracer.jar"
PACKAGE_SCHEMA = "wayheatmaptracer-public-package-v1"
QUALIFICATION_SCHEMA = "wayheatmaptracer-public-qualification-v1"
TIMINGS = Path(__file__).with_name("rc21-junit-seconds.json")
CLASS_NAME = re.compile(r"[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*", re.ASCII)


def balance(classes, durations):
    if len(set(classes)) != len(classes) or len(classes) < SHARDS:
        raise ValueError("JUnit discovery returned insufficient or duplicate classes")
    groups = [[] for _ in range(SHARDS)]
    costs = [0.0] * SHARDS
    weighted = [(max(1.0, durations.get(name, 1.0)), name) for name in classes]
    for seconds, name in sorted(weighted, key=lambda entry: (-entry[0], entry[1])):
        index = min(range(SHARDS), key=lambda index: (costs[index], index))
        groups[index].append(name)
        costs[index] += seconds
    return [sorted(group) for group in groups]


def read_discovery(path):
    classes = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        name, kind, test = line.split("\t", 2)
        if not CLASS_NAME.fullmatch(name) or not test:
            raise ValueError("invalid JUnit discovery entry")
        expected = classes.setdefault(name, {"regular": [], "templates": 0})
        if kind == "test":
            expected["regular"].append(test)
        elif kind == "template":
            expected["templates"] += 1
        else:
            raise ValueError("unknown JUnit discovery entry kind")
    return classes


def read_reports(directory):
    observed = {}
    for report in sorted(directory.glob("TEST-*.xml")):
        if report.is_symlink() or not report.is_file() or report.stat().st_size > 16 * 1024 * 1024:
            raise ValueError("invalid JUnit report file")
        suite = ET.parse(report).getroot()
        name = suite.get("name", "")
        if suite.tag != "testsuite" or not CLASS_NAME.fullmatch(name) or name in observed:
            raise ValueError("invalid or duplicate JUnit class receipt")
        cases = suite.findall("testcase")
        counts = tuple(int(suite.attrib[key]) for key in ("tests", "skipped", "failures", "errors"))
        if not cases or counts != (len(cases), 0, 0, 0):
            raise ValueError(f"JUnit class receipt is not green: {name}")
        identities = Counter()
        for case in cases:
            if any(item.tag in {"failure", "error", "skipped"} for item in case.iter()):
                raise ValueError(f"JUnit class receipt is not green: {name}")
            if case.get("classname") != name or not case.get("name"):
                raise ValueError(f"invalid testcase identity: {name}")
            case_name = case.attrib["name"]
            if (name, case_name) in validation.PRIVATE_FIXTURE_CASES:
                raise ValueError("public receipt contains a private fixture case")
            identities[case_name] += 1
        observed[name] = dict(sorted(identities.items()))
    return observed


def aggregate(report_dir, groups, expected):
    assigned = [name for group in groups for name in group]
    if len(groups) != SHARDS or Counter(assigned) != Counter(expected.keys()):
        raise ValueError("JUnit partition does not match the discovered inventory")
    observed = {}
    shards = []
    for index, group in enumerate(groups):
        receipts = read_reports(report_dir / str(index))
        if set(receipts) != set(group):
            raise ValueError(f"JUnit shard {index} class coverage differs from discovery: "
                             f"missing={sorted(set(group) - receipts.keys())}, "
                             f"unexpected={sorted(receipts.keys() - set(group))}")
        for name, identities in receipts.items():
            regular = Counter(expected[name]["regular"])
            actual = Counter(identities)
            if regular - actual or sum((actual - regular).values()) < expected[name]["templates"]:
                raise ValueError(f"JUnit shard {index} case coverage differs from discovery: {name}")
            if not expected[name]["templates"] and actual != regular:
                raise ValueError(f"JUnit shard {index} case coverage differs from discovery: {name}")
        observed.update(receipts)
        shards.append({"classes": len(receipts), "cases": sum(sum(cases.values()) for cases in receipts.values())})
    return {"classes": len(observed), "cases": sum(shard["cases"] for shard in shards),
            "shards": shards, "testcasesByClass": observed}


def compare_reference(result, reference):
    expected = read_reports(reference)
    observed = result["testcasesByClass"]
    differences = sorted(name for name in expected.keys() | observed.keys()
                         if expected.get(name) != observed.get(name))
    if differences:
        raise ValueError(f"JUnit case identities/counts differ from the unsharded reference: {differences}")


def match_receipt(path, commit, version, digest, run_id, run_attempt):
    record = read_json(path)
    return all(record.get(key) == value for key, value in {
        "schema": QUALIFICATION_SCHEMA, "sourceCommit": commit, "pluginVersion": version,
        "jarSha256": digest, "workflowRunId": run_id, "workflowRunAttempt": run_attempt,
    }.items())


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def checked_commit():
    sha = os.environ["GITHUB_SHA"]
    git = ["git", "-c", f"safe.directory={ROOT}", "-C", str(ROOT)]
    expected = subprocess.check_output(git + ["rev-parse", f"{sha}^{{commit}}"], text=True).strip()
    observed = subprocess.check_output(git + ["rev-parse", "HEAD"], text=True).strip()
    subprocess.run(git + ["diff", "--quiet", "HEAD", "--"], check=True)
    if observed != expected:
        raise ValueError("checked out source does not match the Actions event SHA")
    return observed


def package_candidate(discovery, destination, base):
    commit = checked_commit()
    validation.check_artifact()
    jar = ROOT / "build/libs" / BASENAME
    classes = read_discovery(discovery)
    receipt = {"schema": PACKAGE_SCHEMA, "sourceCommit": commit, "diffBase": base,
               "pluginVersion": validation.expected_plugin_version(), "jarSha256": validation.sha256_file(jar),
               "workflowRunId": os.environ["GITHUB_RUN_ID"],
               "workflowRunAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
               "discovery": classes, "shards": balance(classes, read_json(TIMINGS))}
    validation.atomic_json(destination, receipt)
    print(f"Assigned {len(classes)} public classes to four shards for {commit}")


def checked_package(package):
    receipt = read_json(package / "package.json")
    jar = package / BASENAME
    if (receipt["schema"] != PACKAGE_SCHEMA or receipt["sourceCommit"] != checked_commit()
            or receipt["workflowRunId"] != os.environ["GITHUB_RUN_ID"]
            or receipt["pluginVersion"] != validation.expected_plugin_version()
            or receipt["jarSha256"] != validation.sha256_file(jar)):
        raise ValueError("candidate package provenance is inconsistent")
    return receipt, jar


def run_shard(package, number):
    receipt, jar = checked_package(package)
    command = ["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24", "sh", "gradlew", "test",
               "--console=plain", "-PvalidationProfile=public", "-I", "scripts/ci/public-junit.init.gradle",
               f"-PpublicCandidateJar={jar.resolve()}"]
    for name in receipt["shards"][number]:
        command.extend(("--tests", name))
    subprocess.run(command, cwd=ROOT, check=True)
    validation.atomic_json(ROOT / "build/test-results/test/shard-package.json", shard_identity(receipt, number))


def package_identity(receipt):
    return {"sourceCommit": receipt["sourceCommit"], "jarSha256": receipt["jarSha256"],
            "workflowRunId": receipt["workflowRunId"], "packageRunAttempt": receipt["workflowRunAttempt"]}


def shard_identity(receipt, number):
    return {**package_identity(receipt), "shard": number}


def gui_identity(receipt, report_id):
    return {**package_identity(receipt), "report": report_id}


def record_gui(package, report_dir):
    receipt, _ = checked_package(package)
    if (read_json(report_dir / "summary.json").get("status") != "PASS"
            or (report_dir / "host-runtime.json").stat().st_size == 0):
        raise ValueError("GUI qualification requires a passing summary and host receipt")
    validation.atomic_json(report_dir / "gui-package.json", gui_identity(receipt, report_dir.name))


def expected_gui_reports():
    import yaml

    workflow_path = ROOT / ".github/workflows/build.yml"
    workflow = yaml.load(workflow_path.read_text(encoding="utf-8"), Loader=yaml.BaseLoader)
    rows = workflow["jobs"]["public-gui-smoke"]["strategy"]["matrix"]["include"]
    reports = [row["report"] for row in rows]
    if (not reports or len(reports) != len(set(reports))
            or not all(re.fullmatch(r"public-gui-smoke-[a-z0-9-]+", name) for name in reports)):
        raise ValueError("invalid public GUI matrix report identities")
    return reports


def verify_gui_receipts(receipt, gui_reports):
    reports = expected_gui_reports()
    for report in reports:
        path = gui_reports / f"rc-gui-{report}" / "gui-package.json"
        if not path.is_file() or path.is_symlink():
            raise ValueError(f"Missing GUI package receipt for {report}")
        if read_json(path) != gui_identity(receipt, report):
            raise ValueError(f"GUI job {report} did not run against the package being qualified")
    return reports


def qualify(package, reports, gui_reports, output):
    receipt, _ = checked_package(package)
    for index in range(SHARDS):
        if read_json(reports / str(index) / "shard-package.json") != shard_identity(receipt, index):
            raise ValueError(f"JUnit shard {index} did not run against the package being qualified")
    gui = verify_gui_receipts(receipt, gui_reports)
    junit = aggregate(reports, receipt.pop("shards"), receipt.pop("discovery"))
    validation.atomic_json(output, {**receipt, "schema": QUALIFICATION_SCHEMA,
                                    "packageRunAttempt": receipt["workflowRunAttempt"],
                                    "workflowRunAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
                                    "junit": junit, "gui": gui})
    print(f"Qualified {junit['cases']} public JUnit cases in {junit['classes']} classes, {len(gui)} headed cases")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    package = commands.add_parser("package")
    package.add_argument("discovery", type=Path)
    package.add_argument("receipt", type=Path)
    package.add_argument("diff_base")
    shard = commands.add_parser("shard")
    shard.add_argument("package", type=Path)
    shard.add_argument("number", type=int, choices=range(SHARDS))
    verify = commands.add_parser("verify-package")
    verify.add_argument("package", type=Path)
    gui = commands.add_parser("record-gui")
    gui.add_argument("package", type=Path)
    gui.add_argument("report", type=Path)
    final = commands.add_parser("qualify")
    final.add_argument("package", type=Path)
    final.add_argument("reports", type=Path)
    final.add_argument("gui_reports", type=Path)
    final.add_argument("receipt", type=Path)
    compare = commands.add_parser("compare-unsharded")
    compare.add_argument("receipt", type=Path)
    compare.add_argument("reference", type=Path)
    tagged = commands.add_parser("verify-tag")
    tagged.add_argument("artifact", type=Path)
    tagged.add_argument("run_id")
    tagged.add_argument("run_attempt")
    args = parser.parse_args()
    if args.command == "package":
        package_candidate(args.discovery, args.receipt, args.diff_base)
    elif args.command == "shard":
        run_shard(args.package, args.number)
    elif args.command == "verify-package":
        checked_package(args.package)
    elif args.command == "record-gui":
        record_gui(args.package, args.report)
    elif args.command == "qualify":
        qualify(args.package, args.reports, args.gui_reports, args.receipt)
    elif args.command == "compare-unsharded":
        compare_reference(read_json(args.receipt)["junit"], args.reference)
        print("Qualified JUnit testcase identities and multiplicities match the unsharded reference")
    else:
        version = validation.expected_plugin_version()
        if os.environ["GITHUB_REF_NAME"] != f"v{version}" or not match_receipt(
                args.artifact / "qualification.json", checked_commit(), version,
                validation.sha256_file(args.artifact / BASENAME), args.run_id, args.run_attempt):
            raise ValueError("no matching qualification receipt for this tag")


if __name__ == "__main__":
    main()
