"""Exercise the candidate qualification evidence gates with synthetic receipts."""

import importlib.util
import json
from pathlib import Path

import pytest

SPEC = importlib.util.spec_from_file_location(
    "rc_qualification", Path(__file__).resolve().parents[1] / "ci" / "rc-qualification.py")
assert SPEC and SPEC.loader
RC = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RC)


BASE = "a" * 40
CLASSES = [f"example.Example{n}Test" for n in range(8)]


def suite(directory, class_name, names, attributes='skipped="0" failures="0" errors="0"'):
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"TEST-{class_name}.xml"
    cases = "".join(f'<testcase classname="{class_name}" name="{name}"/>' for name in names)
    path.write_text(f'<testsuite name="{class_name}" tests="{len(names)}" {attributes}>{cases}</testsuite>')
    return path


def test_balance_uses_durations_but_never_as_inventory():
    timings = dict(zip(CLASSES[:6], [14, 12, 10, 8, 6, 4]))
    timings["example.DeletedTest"] = 10000
    groups = RC.balance(CLASSES, timings)
    assert len(groups) == 4
    assert sorted(name for group in groups for name in group) == sorted(CLASSES)
    assert RC.balance(list(reversed(CLASSES)), timings) == groups
    assert max(sum(timings.get(name, 0) for name in group) for group in groups) <= 14


def test_shard_coverage_checks_every_suite_case_and_count(tmp_path):
    groups = RC.balance(CLASSES, {})
    expected = {name: {"regular": ["test()"], "templates": 0} for name in CLASSES}
    for number, group in enumerate(groups):
        for name in group:
            suite(tmp_path / str(number), name, ["test()"])
    result = RC.aggregate(tmp_path, groups, expected)
    assert result["classes"] == result["cases"] == 8
    reference = tmp_path / "reference"
    for name in CLASSES:
        suite(reference, name, ["test()"])
    RC.compare_reference(result, reference)
    suite(reference, CLASSES[0], ["other()"])
    with pytest.raises(ValueError, match="unsharded"):
        RC.compare_reference(result, reference)
    first = groups[0][0]
    path = suite(tmp_path / "0", first, ["test()"], 'skipped="1" failures="0" errors="0"')
    with pytest.raises(ValueError, match="green"):
        RC.aggregate(tmp_path, groups, expected)
    path.unlink()
    with pytest.raises(ValueError, match="class coverage"):
        RC.aggregate(tmp_path, groups, expected)
    suite(tmp_path / "0", first, ["wrong()"])
    with pytest.raises(ValueError, match="case coverage"):
        RC.aggregate(tmp_path, groups, expected)


def test_public_gate_rejects_private_cases(tmp_path):
    class_name, method = next(iter(RC.validation.PRIVATE_FIXTURE_CASES))
    suite(tmp_path, class_name, [method])
    with pytest.raises(ValueError, match="private"):
        RC.read_reports(tmp_path)


def test_wrong_commit_version_or_jar_hash_blocks_a_provenance_match(tmp_path):
    receipt = {"schema": RC.QUALIFICATION_SCHEMA, "sourceCommit": BASE,
               "pluginVersion": "0.22.0-rc.22", "jarSha256": "d" * 64,
               "workflowRunId": "21", "workflowRunAttempt": "1"}
    path = tmp_path / "qualification.json"
    path.write_text(json.dumps(receipt))
    assert RC.match_receipt(path, BASE, "0.22.0-rc.22", "d" * 64, "21", "1")
    assert not RC.match_receipt(path, "b" * 40, "0.22.0-rc.22", "d" * 64, "21", "1")
    assert not RC.match_receipt(path, BASE, "0.22.0-rc.20", "d" * 64, "21", "1")
    assert not RC.match_receipt(path, BASE, "0.22.0-rc.22", "e" * 64, "21", "1")
    assert not RC.match_receipt(path, BASE, "0.22.0-rc.22", "d" * 64, "21", "2")


def test_qualification_requires_all_shards_to_bind_the_identical_package(tmp_path, monkeypatch):
    groups = RC.balance(CLASSES, {})
    expected = {name: {"regular": ["test()"], "templates": 0} for name in CLASSES}
    receipt = {"sourceCommit": BASE, "jarSha256": "d" * 64, "workflowRunId": "21",
               "workflowRunAttempt": "1", "shards": groups, "discovery": expected}
    monkeypatch.setattr(RC, "checked_package", lambda package: (receipt.copy(), None))
    monkeypatch.setenv("GITHUB_RUN_ATTEMPT", "2")
    monkeypatch.setattr(RC, "verify_gui_receipts", lambda receipt, reports: [])
    for number, group in enumerate(groups):
        directory = tmp_path / str(number)
        for name in group:
            suite(directory, name, ["test()"])
        (directory / "shard-package.json").write_text(json.dumps(RC.shard_identity(receipt, number)))
    path = tmp_path / "qualification.json"
    RC.qualify(None, tmp_path, tmp_path / "gui", path)
    result = json.loads(path.read_text())
    assert result["packageRunAttempt"] == "1"
    assert result["workflowRunAttempt"] == "2"
    assert result["junit"]["cases"] == len(CLASSES)
    (tmp_path / "2" / "shard-package.json").write_text(
        json.dumps(RC.shard_identity({**receipt, "jarSha256": "e" * 64}, 2)))
    with pytest.raises(ValueError, match="did not run against"):
        RC.qualify(None, tmp_path, tmp_path / "gui", path)


def test_gui_qualification_requires_every_matrix_receipt_for_the_same_jar(tmp_path, monkeypatch):
    report_ids = ["public-gui-smoke-first", "public-gui-smoke-second"]
    monkeypatch.setattr(RC, "expected_gui_reports", lambda: report_ids)
    package = {"sourceCommit": BASE, "jarSha256": "d" * 64, "workflowRunId": "21",
               "workflowRunAttempt": "1"}
    for report in report_ids:
        directory = tmp_path / f"rc-gui-{report}"
        directory.mkdir()
        (directory / "gui-package.json").write_text(json.dumps(RC.gui_identity(package, report)))
    assert RC.verify_gui_receipts(package, tmp_path) == report_ids
    path = tmp_path / f"rc-gui-{report_ids[0]}" / "gui-package.json"
    path.write_text(json.dumps(RC.gui_identity({**package, "jarSha256": "e" * 64}, report_ids[0])))
    with pytest.raises(ValueError, match="GUI job.*did not run against"):
        RC.verify_gui_receipts(package, tmp_path)
    path.unlink()
    with pytest.raises(ValueError, match="Missing GUI package receipt"):
        RC.verify_gui_receipts(package, tmp_path)
