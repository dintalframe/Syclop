"""Local report validation tests; no Android SDK, services, media or network."""

import copy
import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SPEC = importlib.util.spec_from_file_location("source_discovery_report", Path(__file__).with_name("source_discovery_report.py"))
report = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(report)


def run_records(revision="baseline", repeats=20, warmups=1, controls=True):
    header = dict(report.SCOPES, record="header", schema=report.SCHEMA, revision=revision,
                  retry="full" if revision == "baseline" else "selective", repeats=repeats,
                  warmups=warmups, controls=controls, sample_timeout_ms=10000, media_bytes=200,
                  media_sha256="a" * 64,
                  provider_delay_ms=[60, 180, 120, 240], native_delay_ms=30)
    rows = []
    for fixture, phase, warmup, iteration in sorted(report.expected_keys(header)):
        control = phase.startswith("control_")
        recovery = phase == "recovery"
        calls = ([0, 0, 0, 0] if phase == "warm" else
                 [0, 0, 0, 1] if recovery and revision == "candidate" else [1, 1, 1, 1])
        status = phase[len("control_"):] if control else "ok"
        row = dict(record="sample", fixture=fixture, phase=phase, warmup=warmup, iteration=iteration,
                   validated=True, status=status, search_status=status if control else "sources",
                   resolution_status="not_attempted" if control else "ok",
                   playback_status="not_attempted" if control else "first_frame",
                   stream_calls=calls, meta_calls=report.expected_meta_calls(header["retry"], phase),
                   native_calls=0 if control or phase == "warm" else 1,
                   provider_error_responses=0, provider_empty_responses=1 if sum(calls) == 4 else 0,
                   raw_streams_returned=0 if phase == "warm" else 1 if sum(calls) == 1 else 3,
                   source_count=0 if control else 3, duplicates=0,
                   retained_initial_count=2 if recovery else 0,
                   retained_min_count=2 if recovery and revision == "candidate" else 0,
                   byte_transport_opens=0 if control else 1, byte_transport_bytes=0 if control else 200,
                   surface_images=0 if control else 1, rendered_frames=0 if control else 1,
                   first_selector_calls=0 if control else 1, recovery_selector_calls=1 if recovery else 0,
                   search_error_events=1 if revision == "baseline" and status in ("no_matches", "provider_error") else 0)
        timing = 9000 if warmup else 10 + iteration
        row.update(first_selectable_ms=timing, resolution_ms=timing + 1,
                   first_frame_ms=timing + 2, search_complete_ms=timing + 3,
                   first_recovered_ms=timing + 0.5 if recovery else -1)
        if control:
            errors, empty, returned = {"no_matches": (0, 4, 0), "hidden_results": (0, 1, 3),
                                       "provider_error": (4, 0, 0)}[status]
            row.update(provider_error_responses=errors, provider_empty_responses=empty,
                       raw_streams_returned=returned)
            for name in report.TIMINGS:
                if name != "search_complete_ms":
                    row[name] = -1
        rows.append(row)
    return [header] + rows + [dict(record="summary", samples=len(rows), invalid_samples=0, validated=True)]


class DiscoveryReportTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)

    def write(self, records, name="run.jsonl"):
        path = self.directory / name
        path.write_text("\n".join(json.dumps(row) for row in records) + "\n", encoding="utf-8")
        return path

    def assert_invalid(self, records, code):
        summary = report.summarize([self.write(records)])
        self.assertFalse(summary["valid"])
        self.assertEqual(code, summary["errors"][0]["code"])
        self.assertNotIn("revisions", summary)

    def test_matched_revisions_exclude_warmups_and_use_nearest_rank_p95(self):
        paths = [self.write(run_records("baseline"), "baseline.jsonl"),
                 self.write(run_records("candidate"), "candidate.jsonl")]
        summary = report.summarize(paths)
        self.assertTrue(summary["valid"])
        baseline = summary["revisions"]["baseline"]
        candidate = summary["revisions"]["candidate"]
        self.assertEqual(240, baseline["measured_samples"])
        fresh = next(row for row in baseline["groups"] if row["fixture"] == "movie" and row["phase"] == "fresh")
        self.assertEqual({"samples": 20, "median": 19.5, "p95": 28}, fresh["timings"]["first_selectable_ms"])
        old_recovery = next(row for row in baseline["aggregate_across_fixtures"] if row["phase"] == "recovery")
        new_recovery = next(row for row in candidate["aggregate_across_fixtures"] if row["phase"] == "recovery")
        self.assertEqual(240, old_recovery["calls"]["streams"])
        self.assertEqual(60, new_recovery["calls"]["streams"])
        self.assertEqual(60, old_recovery["calls"]["successful_empty_responses"])
        self.assertEqual(0, new_recovery["calls"]["successful_empty_responses"])
        self.assertEqual(60, old_recovery["calls"]["metadata"])
        self.assertEqual(0, new_recovery["calls"]["metadata"])
        self.assertEqual({"first_result": 180, "recovered_result": 60}, baseline["successful_source_branches"]["selection_calls"])
        self.assertEqual(baseline["successful_source_branches"]["selection_calls"],
                         candidate["successful_source_branches"]["selection_calls"])
        self.assertEqual("milliseconds", summary["units"]["timings"])

    def test_compare_two_selective_revisions_without_relaxing_baseline_checks(self):
        before = run_records("candidate", repeats=1, warmups=0)
        before[0]["revision"] = "baseline"
        first = self.write(before, "merged.jsonl")
        second = self.write(run_records("candidate", repeats=1, warmups=0), "new.jsonl")
        result = report.summarize([first, second])
        self.assertTrue(result["valid"])
        for revision in ("baseline", "candidate"):
            data = result["revisions"][revision]
            self.assertEqual("selective", data["retry"])
            recovery = next(row for row in data["aggregate_across_fixtures"] if row["phase"] == "recovery")
            self.assertEqual([0, 0, 0, 3], recovery["calls"]["streams_by_provider"])
            self.assertEqual(0, recovery["calls"]["metadata"])
        recovery = next(row for row in before if row.get("phase") == "recovery")
        recovery["retained_min_count"] = 0
        self.assert_invalid(before, "retained_sources_lost")
        recovery["retained_min_count"] = 2
        recovery["meta_calls"] = [0, 0, 1, 0]
        self.assert_invalid(before, "metadata_call_expectation_failed")

    def test_cannot_pool_full_and_selective_baselines(self):
        old = self.write(run_records(repeats=1, warmups=0), "release.jsonl")
        merged = run_records("candidate", repeats=1, warmups=0)
        merged[0]["revision"] = "baseline"
        current = self.write(merged, "merged.jsonl")
        for paths in ([old, current], [current, old]):
            summary = report.summarize(paths)
            self.assertFalse(summary["valid"])
            self.assertEqual("mixed_retry_modes", summary["errors"][0]["code"])

    def test_stage_distributions_pair_events_and_time_the_source_actually_played(self):
        rows = run_records("candidate", repeats=2, warmups=1)
        recoveries = [row for row in rows if row.get("phase") == "recovery" and
                      row["fixture"] == "movie" and not row["warmup"]]
        recoveries[0].update(first_recovered_ms=60, resolution_ms=70, first_frame_ms=130,
                             search_complete_ms=90)
        recoveries[1].update(first_recovered_ms=20, resolution_ms=40, first_frame_ms=200,
                             search_complete_ms=60)
        data = report.summarize([self.write(rows)])["revisions"]["candidate"]
        movie = next(row for row in data["groups"] if row["fixture"] == "movie" and row["phase"] == "recovery")
        self.assertEqual({"samples": 2, "median": 15, "p95": 20}, movie["timings"]["selection_to_link_ms"])
        self.assertEqual({"samples": 2, "median": 110, "p95": 160}, movie["timings"]["link_to_frame_ms"])
        fresh = next(row for row in data["groups"] if row["phase"] == "fresh")
        self.assertEqual(1, fresh["timings"]["selection_to_link_ms"]["median"])
        for control in data["controls"].values():
            self.assertEqual(0, control["timings"]["link_to_frame_ms"]["samples"])
            self.assertEqual(0, control["timings"]["selection_to_link_ms"]["samples"])

    def test_controls_remain_separate_from_successful_startup(self):
        summary = report.summarize([self.write(run_records(repeats=1, warmups=0))])
        baseline = summary["revisions"]["baseline"]
        self.assertEqual(9, baseline["successful_source_branches"]["samples"])
        controls = baseline["controls"]
        self.assertEqual(4, controls["no_matches"]["calls"]["successful_empty_responses"])
        self.assertEqual(4, controls["no_matches"]["calls"]["metadata"])
        self.assertEqual(1, controls["hidden_results"]["calls"]["metadata"])
        self.assertEqual(0, controls["provider_error"]["calls"]["metadata"])
        self.assertEqual(3, controls["hidden_results"]["calls"]["raw_streams_returned"])
        self.assertEqual(4, controls["provider_error"]["calls"]["error_responses"])
        self.assertEqual(0, controls["no_matches"]["timings"]["first_frame_ms"]["samples"])

    def test_missing_summary_or_missing_sample_fails_closed(self):
        records = run_records(repeats=1, warmups=0)
        self.assert_invalid(records[:-1], "incomplete_summary")
        self.assert_invalid(records[:1] + records[2:], "incomplete_samples")

    def test_duplicate_sample_or_run_cannot_inflate_measurements(self):
        records = run_records(repeats=1, warmups=0)
        self.assert_invalid(records[:-1] + [copy.deepcopy(records[1]), records[-1]], "duplicate_sample")
        first = self.write(records, "first.jsonl")
        second = self.write(records, "copy.jsonl")
        self.assertEqual("duplicate_run", report.summarize([first, second])["errors"][0]["code"])

    def test_selective_retry_full_refresh_or_lost_rows_is_rejected(self):
        records = run_records("candidate", repeats=1, warmups=0)
        recovery = next(row for row in records if row.get("phase") == "recovery")
        recovery["stream_calls"] = [1, 1, 1, 1]
        self.assert_invalid(records, "provider_call_expectation_failed")
        recovery["stream_calls"] = [0, 0, 0, 1]
        recovery["retained_min_count"] = 1
        self.assert_invalid(records, "retained_sources_lost")

    def test_metadata_expectations_distinguish_release_fallback_and_candidate(self):
        for revision in ("baseline", "candidate"):
            records = run_records(revision, repeats=1, warmups=0)
            self.assertTrue(report.summarize([self.write(records)])["valid"])
            fresh = next(row for row in records if row.get("phase") == "fresh")
            self.assertEqual([0, 0, 1, 0] if revision == "baseline" else [0, 0, 0, 0], fresh["meta_calls"])
            fresh["meta_calls"] = [0, 0, 0, 0] if revision == "baseline" else [0, 0, 1, 0]
            self.assert_invalid(records, "metadata_call_expectation_failed")

    def test_invalid_rendering_nonfinite_time_and_failed_sample_are_rejected(self):
        for field, value, expected in (("surface_images", 0, "missing_rendered_output"),
                                        ("first_frame_ms", float("nan"), "invalid_json_number"),
                                        ("validated", False, "sample_not_validated")):
            with self.subTest(field=field):
                records = run_records(repeats=1, warmups=0)
                row = next(row for row in records if row.get("phase") == "fresh")
                row[field] = value
                self.assert_invalid(records, expected)

    def test_recovery_cannot_precede_selectability_or_follow_search_completion(self):
        for revision in ("baseline", "candidate"):
            for recovered in (9, 30):
                with self.subTest(revision=revision, recovered=recovered):
                    records = run_records(revision, repeats=1, warmups=0)
                    row = next(row for row in records if row.get("phase") == "recovery")
                    row.update(first_selectable_ms=10, first_recovered_ms=recovered,
                               search_complete_ms=20, resolution_ms=40, first_frame_ms=50)
                    self.assert_invalid(records, "invalid_recovery_timing")

    def test_recovery_order_allows_equal_timestamps_and_resolution_after_completion(self):
        for revision in ("baseline", "candidate"):
            for recovered, completed in ((10, 10), (15, 20)):
                with self.subTest(revision=revision, recovered=recovered, completed=completed):
                    records = run_records(revision, repeats=1, warmups=0)
                    row = next(row for row in records if row.get("phase") == "recovery")
                    row.update(first_selectable_ms=10, first_recovered_ms=recovered,
                               search_complete_ms=completed, resolution_ms=40, first_frame_ms=50)
                    self.assertTrue(report.summarize([self.write(records)])["valid"])

    def test_previous_selection_harness_evidence_cannot_be_used_or_mixed(self):
        records = run_records(repeats=1, warmups=0)
        records[0]["schema"] = 1
        self.assert_invalid(records, "invalid_header")
        records[0]["schema"] = report.SCHEMA
        del records[0]["selection_scope"]
        self.assert_invalid(records, "invalid_fixture_scope")
        baseline = self.write(run_records(repeats=1, warmups=0), "baseline.jsonl")
        old_candidate = run_records("candidate", repeats=1, warmups=0)
        old_candidate[0]["schema"] = 1
        summary = report.summarize([baseline, self.write(old_candidate, "candidate-old.jsonl")])
        self.assertFalse(summary["valid"])
        self.assertEqual(2, summary["errors"][0]["input"])
        self.assertEqual("invalid_header", summary["errors"][0]["code"])
        self.assertNotIn("revisions", summary)

    def test_selection_counts_reject_extra_missing_and_control_ranking(self):
        for phase, field, value in (("fresh", "first_selector_calls", 2),
                                     ("warm", "recovery_selector_calls", 1),
                                     ("recovery", "recovery_selector_calls", 0),
                                     ("recovery", "recovery_selector_calls", 2),
                                     ("control_hidden_results", "first_selector_calls", 1)):
            with self.subTest(phase=phase, field=field, value=value):
                records = run_records(repeats=1, warmups=0)
                next(row for row in records if row.get("phase") == phase)[field] = value
                self.assert_invalid(records, "unexpected_selector_work")
        records = run_records(repeats=1, warmups=0)
        del records[1]["first_selector_calls"]
        self.assert_invalid(records, "invalid_sample_count")

    def test_successful_startup_cannot_mask_a_late_search_error(self):
        records = run_records(repeats=1, warmups=0)
        next(row for row in records if row.get("phase") == "fresh")["search_error_events"] = 1
        self.assert_invalid(records, "unexpected_search_error")

    def test_only_recognized_labels_and_numbers_reach_output(self):
        marker = "https://private.invalid/token-do-not-copy"
        records = run_records(repeats=1, warmups=0)
        records[1]["unrecognized_provider_content"] = marker
        summary = report.summarize([self.write(records)])
        self.assertTrue(summary["valid"])
        self.assertNotIn(marker, json.dumps(summary))
        records[1]["fixture"] = marker
        summary = report.summarize([self.write(records)])
        self.assertFalse(summary["valid"])
        self.assertNotIn(marker, json.dumps(summary))

    def test_unmatched_settings_and_wrong_build_expectations_are_rejected(self):
        first = self.write(run_records(repeats=1), "baseline.jsonl")
        second = self.write(run_records("candidate", repeats=2), "candidate.jsonl")
        self.assertEqual("mismatched_run_configuration", report.summarize([first, second])["errors"][0]["code"])
        records = run_records("candidate", repeats=1)
        records[0]["retry"] = "full"
        self.assert_invalid(records, "invalid_retry_expectation")

    def test_identical_length_media_must_have_the_same_sha256(self):
        first = self.write(run_records(repeats=1), "baseline.jsonl")
        records = run_records("candidate", repeats=1)
        records[0]["media_sha256"] = "b" * 64
        second = self.write(records, "candidate.jsonl")
        self.assertEqual("mismatched_media_sha256", report.summarize([first, second])["errors"][0]["code"])
        records[0]["media_sha256"] = "private-input"
        self.assert_invalid(records, "invalid_media_sha256")

    def test_failed_runs_retain_only_sanitized_measured_stage_counts(self):
        records = run_records(repeats=1, warmups=1)
        failure = next(row for row in records if row.get("phase") == "fresh" and not row["warmup"])
        failure.update(validated=False, status="timeout", resolution_status="ok", playback_status="failed",
                       private_provider_content="https://private.invalid/secret")
        warmup = next(row for row in records if row.get("phase") == "fresh" and row["warmup"])
        warmup.update(validated=False, status="decode_failed", playback_status="failed")
        unknown = next(row for row in records if row.get("phase") == "warm" and not row["warmup"])
        unknown.update(validated=False, status="https://private.invalid/secret", playback_status="private-value")
        records[-1].update(validated=False, invalid_samples=3)
        summary = report.summarize([self.write(records)])
        self.assertFalse(summary["valid"])
        self.assertNotIn("revisions", summary)
        counts = summary["observed_failures_by_input"][0]
        self.assertEqual(2, counts["samples"])
        self.assertEqual({"timeout": 1}, counts["status"])
        self.assertEqual({"failed": 1}, counts["playback_status"])
        self.assertNotIn("private", json.dumps(summary))
        self.assertTrue(summary["failure_counts_warmups_excluded"])

    def test_duplicate_json_keys_are_rejected_without_echoing_input(self):
        path = self.directory / "duplicate.jsonl"
        path.write_text('{"record":"header","record":"private-value"}\n', encoding="utf-8")
        summary = report.summarize([path])
        self.assertEqual("duplicate_json_key", summary["errors"][0]["code"])
        self.assertNotIn("private-value", json.dumps(summary))

    def test_huge_timing_and_integer_overflow_are_sanitized(self):
        for field, value, code in (("first_frame_ms", 10 ** 1000, "invalid_json_number"),
                                    ("first_frame_ms", 1e308, "invalid_sample_timing"),
                                    ("first_frame_ms", report.MAX_INTEGER, "invalid_sample_timing"),
                                    ("surface_images", report.MAX_INTEGER + 1, "invalid_json_number")):
            with self.subTest(field=field, value_type=type(value).__name__):
                records = run_records(repeats=1, warmups=0)
                next(row for row in records if row.get("phase") == "fresh")[field] = value
                self.assert_invalid(records, code)

    def test_type_errors_and_boolean_numeric_headers_fail_closed(self):
        for location, field, value, code in (
                ("header", "repeats", {"private-value": 1}, "invalid_repeat_count"),
                ("header", "schema", True, "invalid_header"),
                ("summary", "samples", 12.0, "incomplete_summary"),
                ("fresh", "first_frame_ms", {"private-value": 1}, "invalid_sample_timing"),
                ("fresh", "surface_images", [1], "invalid_sample_count"),
                ("fresh", "stream_calls", "private-value", "invalid_provider_calls")):
            with self.subTest(location=location, field=field):
                records = run_records(repeats=1, warmups=0)
                row = records[0] if location == "header" else records[-1] if location == "summary" else next(
                    row for row in records if row.get("phase") == location)
                row[field] = value
                self.assert_invalid(records, code)

    def test_cli_rejects_overflow_exponents_deep_nesting_and_wrong_types_with_exit_two(self):
        script = Path(__file__).with_name("source_discovery_report.py")
        for token, code in (("1e99999", "invalid_json_number"),
                            ("1e-99999", "invalid_json_number"),
                            ("9" * 5000, "invalid_json_number"),
                            ("[" * 2000 + '"private-value"' + "]" * 2000, "invalid_json_nesting"),
                            ('{"private-value":1}', "invalid_sample_timing")):
            with self.subTest(code=code, token_length=len(token)):
                path = self.write(run_records(repeats=1, warmups=0))
                text = path.read_text(encoding="utf-8").replace('"first_frame_ms": 12', '"first_frame_ms": ' + token, 1)
                path.write_text(text, encoding="utf-8")
                process = subprocess.run([sys.executable, str(script), str(path)],
                                         capture_output=True, text=True, timeout=10, check=False)
                self.assertEqual(2, process.returncode)
                self.assertEqual("", process.stderr)
                summary = json.loads(process.stdout)
                self.assertFalse(summary["valid"])
                self.assertEqual(code, summary["errors"][0]["code"])
                self.assertNotIn("private-value", process.stdout)
                self.assertNotIn("revisions", summary)

    def test_json_depth_scan_ignores_brackets_inside_strings(self):
        records = run_records(repeats=1, warmups=0)
        records[1]["unrecognized_provider_content"] = '["\\' * 100
        self.assertTrue(report.summarize([self.write(records)])["valid"])


if __name__ == "__main__":
    unittest.main()
