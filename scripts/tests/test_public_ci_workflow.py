"""Semantic checks for the public-only GitHub Actions artifact boundary."""

from __future__ import annotations

from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github" / "workflows" / "build.yml"
PUBLIC_OUTPUT = "$RUNNER_TEMP/josm-public-validation"
ARTIFACT_OUTPUT = "${{ runner.temp }}/josm-public-validation"
HOST_OUTPUT = "${{ runner.temp }}/josm19555-host"


def _workflow() -> dict[str, object]:
    # BaseLoader keeps the GitHub Actions `on` key as a string.
    loaded = yaml.load(WORKFLOW.read_text(encoding="utf-8"), Loader=yaml.BaseLoader)
    assert isinstance(loaded, dict)
    return loaded


def test_diagnostic_engine_metadata_binds_observed_summary_and_approved_selector(tmp_path, monkeypatch) -> None:
    import json

    steps = _workflow()["jobs"]["g004-gui-diagnostic"]["steps"]
    step = next(step for step in steps if step.get("name") == "Write fixed diagnostic-only metadata")
    script = step["run"].split("python3 - <<'PY'\n", 1)[1].rsplit("\nPY", 1)[0]
    monkeypatch.chdir(tmp_path)
    for key, value in {"G004_REPORT": "synthetic-engine", "G004_MODE": "MOVE_EXISTING_NODES",
                       "G004_ORDER": "B_A", "GITHUB_SHA": "a" * 40}.items():
        monkeypatch.setenv(key, value)
    report = tmp_path / "build/reports/synthetic-engine"
    report.mkdir(parents=True)
    for saved, observed in (("PROBABILISTIC", "PROBABILISTIC"), ("CORRIDOR_AWARE", "CORRIDOR_AWARE"),
                            ("LEGACY_V02", "LEGACY_V02"), ("LEGACY_THEN_B", "LEGACY_V02")):
        monkeypatch.setenv("G004_ENGINE", saved)
        original = json.dumps({"status": "PASS", "engine": observed, "actualNativeCalls": 7})
        (report / "summary.json").write_text(original)
        exec(script, {})
        metadata = json.loads((report / "diagnostic-metadata.json").read_text())
        assert metadata["engine"] == observed
        assert metadata["engineRole"] == "observed"
        assert metadata["expectedEngine"] == observed
        assert metadata["savedEngine"] == saved
        assert metadata["sourceCommit"] == "a" * 40
        assert metadata["releaseQualified"] is False
        assert (report / "summary.json").read_text() == original


def test_diagnostic_engine_metadata_keeps_mismatch_and_unavailable_evidence(tmp_path, monkeypatch) -> None:
    import json
    import pytest

    step = next(step for step in _workflow()["jobs"]["g004-gui-diagnostic"]["steps"]
                if step.get("name") == "Write fixed diagnostic-only metadata")
    script = step["run"].split("python3 - <<'PY'\n", 1)[1].rsplit("\nPY", 1)[0]
    monkeypatch.chdir(tmp_path)
    for key, value in {"G004_REPORT": "synthetic-engine", "G004_ENGINE": "CORRIDOR_AWARE",
                       "G004_MODE": "PRECISE_SHAPE", "G004_ORDER": "A_B", "GITHUB_SHA": "b" * 40}.items():
        monkeypatch.setenv(key, value)
    report = tmp_path / "build/reports/synthetic-engine"
    report.mkdir(parents=True)
    (report / "summary.json").write_text(json.dumps({"status": "PASS", "engine": "PROBABILISTIC"}))
    with pytest.raises(SystemExit):
        exec(script, {})
    metadata = json.loads((report / "diagnostic-metadata.json").read_text())
    assert metadata["engine"] == "PROBABILISTIC"
    assert metadata["expectedEngine"] == "CORRIDOR_AWARE"
    (report / "summary.json").unlink()
    exec(script, {})
    metadata = json.loads((report / "diagnostic-metadata.json").read_text())
    assert metadata["engine"] is None
    assert metadata["engineRole"] == "unavailable"
    assert metadata["expectedEngine"] == "CORRIDOR_AWARE"
    for unavailable in (None, 0, ""):
        (report / "summary.json").write_text(json.dumps({"status": "PASS", "engine": unavailable}))
        with pytest.raises(SystemExit):
            exec(script, {})


def test_focused_xml_gate_uses_suite_identity_and_requires_executed_green_tests(tmp_path, monkeypatch) -> None:
    job = _workflow()["jobs"]["g004-focused-tests"]
    assert "github.ref == 'refs/heads/codex/g009-rc17-20261127'" in job["if"]
    assert "github.ref == 'refs/heads/codex/g010-rc18-20261127'" in job["if"]
    assert job["env"]["FOCUSED_SUITE"] == (
        "${{ (github.ref == 'refs/heads/codex/g009-rc17-20261127' || "
        "github.ref == 'refs/heads/codex/g010-rc18-20261127') && "
        "'refs/heads/codex/g004-stepwise-20261119' || github.ref }}"
    )
    focused = next(step for step in job["steps"] if step.get("name") == "Run focused public JUnit tests")
    assert "*V022FixedIntervalEditPlanComposerTest.exactGeographicNoChangeRetainsNativeAssignmentsAndRequiresItsOwnSafeProof" in focused["run"]
    assert "*PublicGuiSmokeContractTest.visiblePreparationWitness*" in focused["run"]
    assert "*PublicGuiSmokeContractTest.visibleInterval*" in focused["run"]
    gate = next(step for step in job["steps"] if step.get("name") == "Require selected JUnit XML after a passing run")
    script = gate["run"].split("python3 - <<'PY'\n", 1)[1].rsplit("\nPY", 1)[0]
    monkeypatch.chdir(tmp_path)
    monkeypatch.setenv("FOCUSED_REF", "refs/heads/codex/g010-rc18-20261127")
    monkeypatch.setenv("FOCUSED_SUITE", "refs/heads/codex/g004-stepwise-20261119")
    reports = tmp_path / "build/test-results/test"
    reports.mkdir(parents=True)
    names = [
        "service.VisibleRefinementWorkflowTest",
        "service.refinement.RefinementAttemptDiagnosticsTest",
        "diagnostics.replay.format15.RefinementLineageCodecTest",
        "service.refinement.RefinementSessionTest",
        "config.PluginPreferencesTest",
        "service.refinement.RefinementRootAuthorityTest",
        "ui.HeatmapSettingsDialogTest",
        "service.V022LiveBPreviewServiceTest",
        "service.refinement.RefinementSmoothingAdapterTest",
        "service.refinement.SmoothingParentBinderTest",
        "service.refinement.SmoothingWorkContextTest",
        "service.refinement.GeometryWorkContextPhaseTest",
        "service.refinement.SourcePreparationCeilingTest",
        "service.refinement.WorkflowSourcePreparationDiagnosticsTest",
        "service.refinement.RefinementRepairContractTest",
        "service.tracing.V022AttemptMemoryLedgerTest",
        "service.refinement.RetainedSmoothingRootTest",
        "service.ModernRefinementBootstrapTest",
        "service.tracing.V022FixedIntervalEditPlanComposerTest",
        "actions.AlignWayActionTest",
        "PublicGuiSmokeContractTest",
        "imagery.VisibleRenderPolicyTest",
        "BenchmarkDecisionComparatorIntegrationTest",
        "ui.V022PreviewStateTest",
        "service.refinement.VisibleEvidencePlanTest",
        "service.refinement.RefinementAcquisitionTest",
        "PublicRefinementMemoryTest",
        "service.refinement.RefinementSourcePreparationTest",
        "service.refinement.ImageCostFieldRouteMemoTest",
        "service.refinement.ImageCostFieldSegmentSupportTest",
        "service.LegacySmoothingBootstrapTest",
        "ui.RefinementControlsTest",
        "ui.RefinementReviewLifecycleTest",
        "actions.StepwiseRefinementApplyTest",
        "actions.StepwiseRefinementOwnershipTest",
        "service.LegacyRefinementWorkflowTest",
        "service.LegacyVisibleRefinementBootstrapTest",
        "service.refinement.RuntimeRefinementDiagnosticsTest",
        "service.refinement.RefinementPipelineTest",
        "service.refinement.RefinementIntervalPlannerTest",
        "actions.OrdinaryModernApplyPreparationTest",
    ]
    for index, name in enumerate(names):
        (reports / f"TEST-randomized-{index}.xml").write_text(
            f'<testsuite name="org.openstreetmap.josm.plugins.wayheatmaptracer.{name}" tests="1" failures="0" errors="0" skipped="0"/>')
    exec(script, {})
    # The upload staging inventory must preserve every suite required by the gate.
    # Gradle may vary package prefixes, while retaining each simple class suffix.
    for index, name in enumerate(names):
        (reports / f"TEST-randomized-{index}.xml").rename(reports / f"TEST-randomized.{name.rsplit('.', 1)[-1]}.xml")
    stage = next(step for step in job["steps"] if step.get("name") == "Stage only selected JUnit XML")
    exec(stage["run"].split("python3 - <<'PY'\n", 1)[1].rsplit("\nPY", 1)[0], {})
    staged = tmp_path / "build/reports/g004-focused-artifact/junit"
    assert {p.name for p in staged.glob("*.xml")} == {p.name for p in reports.glob("*.xml")}
    import pytest
    (reports / "TEST-randomized.VisibleRefinementWorkflowTest.xml").write_text(
        '<testsuite name="org.openstreetmap.josm.plugins.wayheatmaptracer.service.VisibleRefinementWorkflowTest" tests="0" failures="0" errors="0" skipped="0"/>')
    with pytest.raises(SystemExit):
        exec(script, {})


def test_public_artifact_upload_is_exactly_allowlisted_and_gated() -> None:
    workflow = _workflow()
    assert workflow["permissions"] == {"contents": "read"}
    jobs = workflow["jobs"]
    assert isinstance(jobs, dict)
    public = jobs["public-validation"]
    assert isinstance(public, dict)
    assert public.get("continue-on-error") in (None, "false")
    steps = public["steps"]
    assert isinstance(steps, list)
    assert all(step.get("continue-on-error") in (None, "false") for step in steps)
    python = next(step for step in steps if step.get("uses") == "actions/setup-python@v5")
    assert python["with"]["python-version"] == "3.11"
    install = next(step for step in steps if step.get("name") == "Install public validation dependencies")
    assert install["run"] == 'python3 -m pip install "pytest==9.1.1" "PyYAML==6.0.2"'

    runner = next(step for step in steps if step.get("id") == "public-validation")
    assert runner["run"] == (
        "xvfb-run -a -s '-screen 0 1920x1080x24' python3 scripts/run-validation.py --profile public "
        f"--output \"{PUBLIC_OUTPUT}\""
    )

    uploads = [step for step in steps if step.get("uses") == "actions/upload-artifact@v4"]
    assert len(uploads) == 3
    report_upload, jar_upload, host_upload = uploads
    assert report_upload["with"]["name"] == "public-validation-evidence"
    assert report_upload["if"] == "always()"
    assert report_upload["with"]["path"].splitlines() == [
        f"{ARTIFACT_OUTPUT}/reports/java/junit-xml/",
        f"{ARTIFACT_OUTPUT}/reports/java/html/",
        f"{ARTIFACT_OUTPUT}/summary.json",
        f"{ARTIFACT_OUTPUT}/status.json",
        f"{ARTIFACT_OUTPUT}/stages/*.log",
    ]
    assert report_upload["with"]["if-no-files-found"] == "ignore"

    assert jar_upload["with"]["name"] == "public-validated-wayheatmaptracer"
    assert jar_upload["if"] == "steps.public-validation.outcome == 'success'"
    assert jar_upload["with"]["path"] == f"{ARTIFACT_OUTPUT}/artifacts/wayheatmaptracer.jar"
    assert jar_upload["with"]["if-no-files-found"] == "error"

    assert host_upload["if"] == (
        "steps.public-validation.outcome == 'success' && "
        "(github.event_name == 'pull_request' || github.ref_type == 'branch')"
    )
    host_paths = host_upload["with"]["path"].splitlines()
    assert host_paths == [f"{HOST_OUTPUT}/JOSM-Linux-java11-19555.jar", f"{HOST_OUTPUT}/host-runtime.json"]
    assert host_upload["with"]["name"] == "public-validation-josm19555-host"
    assert host_upload["with"]["if-no-files-found"] == "error"
    assert host_upload["with"]["retention-days"] == "5"


def test_missing_highway_smoke_consumes_same_run_candidate_and_host() -> None:
    smoke = _workflow()["jobs"]["missing-highway-gui-smoke"]
    assert smoke["needs"] == ["qualification-route", "public-validation", "rc-package"]
    assert smoke["if"] == (
        "always() && !cancelled() && needs.qualification-route.result == 'success' && "
        "((needs.qualification-route.outputs.mode == 'candidate' && needs.rc-package.result == 'success') || "
        "(needs.qualification-route.outputs.mode == 'ordinary' && needs.public-validation.result == 'success' && "
        "(github.event_name == 'pull_request' || github.ref_type == 'branch')))"
    )
    assert smoke.get("continue-on-error") in (None, "false")
    steps = smoke["steps"]
    assert all(step.get("continue-on-error") in (None, "false") for step in steps)
    downloads = [step for step in steps if step.get("uses") == "actions/download-artifact@v4"]
    assert [step["with"] for step in downloads] == [
        {"name": "public-validated-wayheatmaptracer", "path": "${{ runner.temp }}/missing-highway-candidate"},
        {"name": "public-validation-josm19555-host", "path": HOST_OUTPUT},
        {"artifact-ids": "${{ needs.rc-package.outputs.package-artifact-id }}", "merge-multiple": "true",
         "path": "${{ runner.temp }}/missing-highway-candidate"},
    ]
    assert [step["if"] for step in downloads] == [
        "needs.public-validation.result == 'success'", "needs.public-validation.result == 'success'",
        "needs.rc-package.result == 'success'",
    ]
    package = next(step for step in steps if step.get("name") == "Verify the exact release candidate package")
    assert package["if"] == "needs.rc-package.result == 'success'"
    assert package["run"] == 'python3 scripts/ci/rc-qualification.py verify-package "$RUNNER_TEMP/missing-highway-candidate"'
    host_verify = next(step for step in steps if step.get("name") == "Reverify the original pinned host and receipt")
    assert host_verify["run"] == (
        'python3 scripts/prepare-ci-josm19555.py --output-dir "$RUNNER_TEMP/josm19555-host"'
    )
    run = next(step for step in steps if "missingHighwayGuiSmoke" in step.get("run", ""))
    assert run["env"] == {"ORG_GRADLE_PROJECT_josm19555HostJar": f"{HOST_OUTPUT}/JOSM-Linux-java11-19555.jar"}
    assert run["run"].splitlines() == [
        "xvfb-run -a -s '-screen 0 1920x1080x24' sh gradlew missingHighwayGuiSmoke \\",
        '  -PpublicCandidateJar="$RUNNER_TEMP/missing-highway-candidate/wayheatmaptracer.jar"',
    ]
    assert steps.index(package) < steps.index(host_verify) < steps.index(run)


def test_public_gui_smoke_is_xvfb_gated_and_failure_remains_a_job_failure() -> None:
    workflow = _workflow()
    jobs = workflow["jobs"]
    assert isinstance(jobs, dict)
    public = jobs["public-validation"]
    smoke = jobs["public-gui-smoke"]
    assert isinstance(public, dict) and isinstance(smoke, dict)
    assert smoke.get("continue-on-error") in (None, "false")
    assert smoke["runs-on"] == "ubuntu-24.04"
    assert smoke["needs"] == ["qualification-route", "public-validation", "rc-package"]
    assert "needs.public-validation.result == 'success' || needs.rc-package.result == 'success'" in smoke["if"]
    assert smoke["timeout-minutes"] == "15"
    assert smoke["strategy"] == {
        "fail-fast": "false",
        "matrix": {"include": [
            {"engine": "PROBABILISTIC", "report": "public-gui-smoke-migrate-b", "mode": "PRECISE_SHAPE", "order": "A_B"},
            {"engine": "PROBABILISTIC", "report": "public-gui-smoke-native-interval", "mode": "PRECISE_SHAPE", "order": "INTERVAL"},
            {"engine": "LEGACY_THEN_B", "report": "public-gui-smoke-migrate-sequential", "mode": "PRECISE_SHAPE", "order": "A_B"},
            {"engine": "CORRIDOR_AWARE", "report": "public-gui-smoke-migrate-a", "mode": "MOVE_EXISTING_NODES", "order": "A_B"},
            {"engine": "CORRIDOR_AWARE", "report": "public-gui-smoke-native-a-precise", "mode": "PRECISE_SHAPE", "order": "A_B"},
            {"engine": "PROBABILISTIC", "report": "public-gui-smoke-native-b-move", "mode": "MOVE_EXISTING_NODES", "order": "B_A"},
            {"engine": "PROBABILISTIC", "report": "public-gui-smoke-visible-b-move", "mode": "MOVE_EXISTING_NODES", "order": "VISIBLE_B_A"},
            {"engine": "PROBABILISTIC", "report": "public-gui-smoke-visible-stable-b-move", "mode": "MOVE_EXISTING_NODES", "order": "VISIBLE_B_A_STABLE"},
            {"engine": "LEGACY_V02", "report": "public-gui-smoke-stepwise-precise-a-b", "mode": "PRECISE_SHAPE", "order": "A_B"},
            {"engine": "LEGACY_V02", "report": "public-gui-smoke-stepwise-precise-b-a", "mode": "PRECISE_SHAPE", "order": "B_A"},
            {"engine": "LEGACY_V02", "report": "public-gui-smoke-stepwise-move-a-b", "mode": "MOVE_EXISTING_NODES", "order": "A_B"},
            {"engine": "LEGACY_V02", "report": "public-gui-smoke-stepwise-move-b-a", "mode": "MOVE_EXISTING_NODES", "order": "B_A"},
            {"engine": "LEGACY_V02", "report": "public-gui-smoke-move-to-precise", "mode": "MOVE_EXISTING_NODES", "order": "MOVE_TO_PRECISE"},
        ]},
    }
    steps = smoke["steps"]
    assert isinstance(steps, list)
    assert all(step.get("continue-on-error") in (None, "false") for step in steps)
    assert any(step.get("run") == "command -v xvfb-run" for step in steps)
    smoke_run = next(step for step in steps if "v022PublicGuiSmoke" in step.get("run", ""))
    assert smoke_run["run"] == (
        "timeout 600s xvfb-run -a -s '-screen 0 1920x1080x24' "
        "sh gradlew v022PublicGuiSmoke -PpublicGuiEngine=${{ matrix.engine }} -PpublicGuiAlignmentMode=${{ matrix.mode }} -PpublicGuiRefinementOrder=${{ matrix.order }} --console=plain"
    )
    require_summary = next(step for step in steps if step.get("name") == "Require public GUI smoke summary after a passing run")
    assert require_summary["if"] == "success()"
    assert require_summary["run"] == "test -s build/reports/${{ matrix.report }}/summary.json"
    report_upload = next(step for step in steps if step.get("name") == "Upload public GUI smoke summary")
    assert report_upload["if"] == "always()"
    assert report_upload["with"]["path"] == "build/reports/${{ matrix.report }}/summary.json"
    assert report_upload["with"]["name"] == "${{ matrix.report }}-summary"
    assert report_upload["with"]["if-no-files-found"] == "ignore"


def test_legacy_normal_performance_runs_three_forks_and_uploads_raw_evidence() -> None:
    workflow = _workflow()
    jobs = workflow["jobs"]
    assert isinstance(jobs, dict)
    job = jobs["legacy-normal-performance"]
    assert isinstance(job, dict)
    assert job["runs-on"] == "ubuntu-24.04"
    assert job["timeout-minutes"] == "30"
    steps = job["steps"]
    assert isinstance(steps, list)
    host = next(step for step in steps if step.get("name") == "Prepare pinned JOSM 19555 host")
    assert "scripts/prepare-ci-josm19555.py" in host["run"]
    assert "ORG_GRADLE_PROJECT_josm19555HostJar=" in host["run"]
    assert steps.index(host) < next(index for index, step in enumerate(steps)
                                    if step.get("name") == "Run three fresh public Legacy normal-policy forks")
    run = next(step for step in steps if step.get("name") == "Run three fresh public Legacy normal-policy forks")
    assert "for fork in 0 1 2" in run["run"]
    assert "legacyNormalPerformance" in run["run"]
    assert '-PlegacyNormalPerformanceFork="$fork"' in run["run"]
    assert run["env"]["PERF_ROOT"] == "${{ runner.temp }}/legacy-normal-performance"
    gate = next(step for step in steps if step.get("name") == "Gate raw fork results")
    assert "legacy-normal-performance-gate.py" in gate["run"]
    assert gate["if"] == "always()"
    upload = next(step for step in steps if step.get("uses") == "actions/upload-artifact@v4")
    assert upload["if"] == "always()"
    assert upload["with"]["name"] == "public-legacy-normal-performance"
    assert upload["with"]["if-no-files-found"] == "ignore"
    assert upload["with"]["path"] == "${{ runner.temp }}/legacy-normal-performance/"
    assert upload["with"]["overwrite"] == "true"


def test_tracker_performance_uses_explicit_same_policy_and_retains_failed_forks() -> None:
    job = _workflow()["jobs"]["legacy-tracker-performance"]
    steps = job["steps"]
    run = next(step for step in steps if step.get("name") == "Run three fresh public Legacy tracker-policy forks")
    host = next(step for step in steps if step.get("name") == "Prepare pinned JOSM 19555 host")
    gate = next(step for step in steps if step.get("name") == "Gate raw tracker-policy fork results")
    policy = run["env"]["TRACKER_POLICY"]
    assert policy.startswith("native-reciprocal-support-paired-chord-v")
    assert f"--candidate-policy {policy}" in gate["run"]
    assert steps.index(host) < steps.index(run)
    assert "scripts/prepare-ci-josm19555.py" in host["run"]
    assert "for fork in 0 1 2" in run["run"]
    assert '-PlegacyTrackerPerformancePolicy="$TRACKER_POLICY"' in run["run"]
    assert "legacyNormalPerformancePreflight" not in run["run"]
    assert 'exit "$failed"' in run["run"]
    assert gate["if"] == "always()"
    assert "legacy-tracker-performance-gate.py" in gate["run"]
    for fork in range(3):
        assert f'--fork-dir "$PERF_ROOT/fork-{fork}"' in gate["run"]
    upload = next(step for step in steps if step.get("uses") == "actions/upload-artifact@v4")
    assert upload["if"] == "always()"
    assert upload["with"]["path"] == "${{ runner.temp }}/legacy-tracker-performance/"
    assert upload["with"]["overwrite"] == "true"


def test_rc_package_is_promoted_only_after_every_release_gate():
    jobs = _workflow()["jobs"]
    assert jobs["public-validation"]["if"] == "needs.qualification-route.outputs.mode == 'ordinary'"
    route = jobs["qualification-route"]
    assert route["permissions"] == {"actions": "read", "contents": "read"}
    selection = next(step for step in route["steps"] if step.get("id") == "route")["run"]
    for expression in ('actions/workflows/build.yml/runs', '-f head_sha="$commit"',
                       '.head_repository.full_name == $repo', '.head_sha == $commit', '.conclusion == "success"',
                       'startswith("codex/rc-qualification-")', 'verify-tag', 'mode=ordinary'):
        assert expression in selection
    assert any('git diff --check "$base" "$GITHUB_SHA" --' in step.get("run", "") for step in route["steps"])
    assert jobs["rc-package"]["needs"] == "qualification-route"
    assert jobs["rc-junit"]["needs"] == "rc-package"
    assert jobs["rc-package"]["outputs"]["package-artifact-id"] == "${{ steps.package-artifact.outputs.artifact-id }}"
    for consumer in ("rc-junit", "public-gui-smoke", "rc-qualified"):
        downloads = [step for step in jobs[consumer]["steps"] if step.get("uses") == "actions/download-artifact@v4"]
        exact_package = next(step for step in downloads if "artifact-ids" in step["with"])
        assert exact_package["with"]["artifact-ids"] == "${{ needs.rc-package.outputs.package-artifact-id }}"
        assert exact_package["with"]["merge-multiple"] == "true"
    assert jobs["rc-junit"]["strategy"] == {"fail-fast": "false", "matrix": {"shard": ["0", "1", "2", "3"]}}
    qualification_gates = ["rc-package", "rc-junit", "public-gui-smoke", "missing-highway-gui-smoke",
                           "legacy-normal-performance", "legacy-tracker-performance"]
    assert jobs["rc-qualified"]["needs"] == ["qualification-route", *qualification_gates]
    assert jobs["rc-qualified"]["if"] == " && ".join([
        "always()", "!cancelled()", "needs.qualification-route.result == 'success'",
        "needs.qualification-route.outputs.mode == 'candidate'",
        *(f"needs.{gate}.result == 'success'" for gate in qualification_gates),
    ])
    upload = jobs["rc-qualified"]["steps"][-1]
    assert upload["uses"] == "actions/upload-artifact@v4" and "if" not in upload
    assert upload["with"]["name"] == "qualified-wayheatmaptracer"
    assert upload["with"]["path"].splitlines() == [
        "${{ runner.temp }}/rc-package/wayheatmaptracer.jar",
        "${{ runner.temp }}/rc-package/qualification.json",
    ]
    for gate in ("legacy-normal-performance", "legacy-tracker-performance"):
        assert jobs[gate]["needs"] == "qualification-route"
        assert jobs[gate]["if"] == "needs.qualification-route.outputs.mode != 'qualified-tag'"


def test_candidate_gui_uses_the_package_on_its_runtime_classpath():
    steps = _workflow()["jobs"]["public-gui-smoke"]["steps"]
    package = next(step for step in steps if step.get("name") == "Select and verify the exact candidate package")
    smoke = next(step for step in steps if "v022PublicGuiSmoke" in step.get("run", ""))
    assert steps.index(package) < steps.index(smoke)
    assert 'verify-package "$RUNNER_TEMP/rc-package"' in package["run"]
    assert 'ORG_GRADLE_PROJECT_publicCandidateJar=$RUNNER_TEMP/rc-package/wayheatmaptracer.jar' in package["run"]
    task = (ROOT / "build.gradle.kts").read_text().split('tasks.register<JavaExec>("v022PublicGuiSmoke")', 1)[1]
    assert 'else {\n        require(candidateJar.isFile)' in task
    assert 'classpath = files(candidateJar) + configurations["toolsRuntimeClasspath"]' in task
    assert 'val smokeJar = candidateJar ?: tasks.jar.get().archiveFile.get().asFile' in task
    upload = next(step for step in steps if step.get("name") == "Upload candidate GUI package identity")
    assert upload["if"] == "needs.rc-package.result == 'success'"
    assert upload["with"]["name"] == "rc-gui-${{ matrix.report }}"
    assert upload["with"]["path"] == "build/reports/${{ matrix.report }}/gui-package.json"
    final = _workflow()["jobs"]["rc-qualified"]["steps"]
    assert any(step.get("with", {}).get("pattern") == "rc-gui-*" for step in final)
