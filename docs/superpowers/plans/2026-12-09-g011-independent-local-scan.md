# G011 Independent Local Scan Implementation Plan

> **For agentic workers:** Use superpowers:subagent-driven-development and test-driven development.

**Goal:** Make a manual G011 scan operate on available local imagery independently of optional preparation.

**Spec:** [Missing-highway review in JOSM](../specs/2026-12-06-missing-highway-review-design.md), section on preparing imagery and starting a scan.

**Architecture:** The controller creates one attempt and a scan lease directly on click. The snapshotter inventories readable originals in the downloaded edit footprint. The detector and publication fence use that manifest. The preparation callback updates preparation display only.

**Tech stack:** Java 17, Gradle, JUnit 5 and JOSM 19555.

- [x] Reproduce scanning waiting behind preparation, the idle false empty-cache label, and stale empty-result publication. Add deterministic coverage for denied acquisition, partial and empty cache, late tile arrival, and cancelling preparation during a scan. Preserve manifest and stale publication tests.
- [x] Queue one local-only scan, remove the implicit wait and second scan action, and report complete, partial and no local imagery. Preserve source authority, retention, OSM coverage, cancellation and frozen digest rules.
- [x] Verify headed scanning during blocked preparation, no automatic scan on later tile arrival, and an explicit second click. Retain coverage of both finding categories, navigation, restart and refusal paths. Update README.
- [x] Verify 161 affected tests across 13 suites and all 19 exact-JAR headed JOSM 19555 checks. Independent source review approved the fixes. Record the receipts in the execution ledger.

Production Strava authorization and trusted OSM coverage remain live-test
requirements. This change grants no access, introduces no network call and
does not authorize another publication.
