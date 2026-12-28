#!/usr/bin/env python3
"""Validate and summarize SourceDiscoveryBenchmark JSONL using Python 3 only.

Usage: python3 tools/source_discovery_report.py baseline.jsonl candidate.jsonl
Exit status 2 means the inputs cannot support a comparison. Input content and
paths are never copied into output; only recognized fixture labels and numbers
are emitted. A negative timing in the fixture means that event did not occur.
"""

import argparse
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path
import re
import statistics
import sys


SCHEMA = 2
FIXTURES = ("movie", "episode", "anime")
PHASES = ("fresh", "warm", "recovery")
CONTROLS = ("no_matches", "hidden_results", "provider_error")
TIMINGS = ("first_selectable_ms", "resolution_ms", "first_frame_ms",
           "search_complete_ms", "first_recovered_ms")
COUNT_FIELDS = ("native_calls", "provider_error_responses", "provider_empty_responses",
                "raw_streams_returned", "source_count", "duplicates", "retained_initial_count",
                "retained_min_count", "byte_transport_opens", "byte_transport_bytes",
                "surface_images", "rendered_frames", "first_selector_calls", "recovery_selector_calls",
                "search_error_events")
SCOPES = {
    "scope": "repository-autoplay-native-resolver-media3-image-surface",
    "selection_scope": "first-result-once-recovery-on-arrival-stop-after-launch",
    "warm_scope": "completed-search-resolver-reuse-fresh-decoder",
    "anime_scope": "anime-request-imdb-episode-no-native-mapping",
    "profile_scope": "read-only-primary-id-fixture-service-storage",
    "guest_scope": "debug-local-qemu-android-tv-no-accounts",
}
FAILURE_STATUSES = ("timeout", "resolution_failed", "decode_failed", "surface_failed",
                    "fixture_error", "fixture_assertion")
STAGE_VALUES = {
    "status": ("ok",) + CONTROLS + FAILURE_STATUSES,
    "search_status": ("sources",) + CONTROLS,
    "resolution_status": ("not_attempted", "resolving", "ok", "failed"),
    "playback_status": ("not_attempted", "preparing", "first_frame", "failed"),
}
MAX_INPUT_BYTES = 4 * 1024 * 1024
MAX_RECORDS = 12 * (50 + 5) + 2
MAX_JSON_DEPTH = 16
MAX_INTEGER = (1 << 63) - 1


class InvalidReport(Exception):
    def __init__(self, code, line=0):
        self.code, self.line = code, line
        self.failure_counts = None


def require(condition, code, line=0):
    if not condition:
        raise InvalidReport(code, line)


def integer(value, low=0, high=None):
    return type(value) is int and low <= value <= (MAX_INTEGER if high is None else high)


def json_integer(token):
    # Bound conversion itself, including on Python versions without an integer
    # string-length limit. Android's largest exported integer is a signed Long.
    require(len(token.lstrip("-")) <= 19, "invalid_json_number")
    value = int(token)
    require(-MAX_INTEGER - 1 <= value <= MAX_INTEGER, "invalid_json_number")
    return value


def json_float(token):
    require(len(token) <= 64, "invalid_json_number")
    value = float(token)
    require(math.isfinite(value), "invalid_json_number")
    significand = token.lower().split("e", 1)[0]
    require(value != 0 or not any(char in "123456789" for char in significand), "invalid_json_number")
    return value


def reject_json_constant(_token):
    raise InvalidReport("invalid_json_number")


def check_json_depth(text, line):
    depth, quoted, escaped = 0, False, False
    for char in text:
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char in "[{":
            depth += 1
            require(depth <= MAX_JSON_DEPTH, "invalid_json_nesting", line)
        elif char in "]}":
            depth -= 1


def pairs_without_duplicates(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, "duplicate_json_key")
        result[key] = value
    return result


def expected_keys(header):
    keys = set()
    branches = [(fixture, phase) for fixture in FIXTURES for phase in PHASES]
    if header["controls"]:
        branches += [("movie", "control_" + control) for control in CONTROLS]
    for fixture, phase in branches:
        for warmup, count in ((True, header["warmups"]), (False, header["repeats"])):
            keys.update((fixture, phase, warmup, iteration) for iteration in range(count))
    return keys


def expected_meta_calls(retry, phase):
    if retry == "selective" or phase in ("warm", "control_provider_error"):
        return [0, 0, 0, 0]
    if phase == "control_no_matches":
        return [1, 1, 1, 1]
    return [0, 0, 1, 0]


def observed_failures(rows):
    """Keep recognized stage counters even when the run fails validation."""
    counts = {stage: Counter() for stage in STAGE_VALUES}
    samples = 0
    phases = PHASES + tuple("control_" + control for control in CONTROLS)
    for row in rows:
        if row.get("record") != "sample" or row.get("warmup") is not False:
            continue
        if row.get("fixture") not in FIXTURES or row.get("phase") not in phases:
            continue
        if row.get("validated") is not False and row.get("status") not in FAILURE_STATUSES:
            continue
        recognized = False
        for stage, allowed in STAGE_VALUES.items():
            value = row.get(stage)
            if type(value) is str and value in allowed:
                counts[stage][value] += 1
                recognized = True
        samples += int(recognized)
    return {"samples": samples, **{stage: dict(sorted(values.items())) for stage, values in counts.items()}}


def validate_header(header):
    require(header.get("record") == "header" and type(header.get("schema")) is int and
            header["schema"] == SCHEMA, "invalid_header")
    revision = header.get("revision")
    require(revision in ("baseline", "candidate"), "invalid_revision")
    require(header.get("retry") == "selective" or (revision == "baseline" and header.get("retry") == "full"),
            "invalid_retry_expectation")
    require(integer(header.get("repeats"), 1, 50) and integer(header.get("warmups"), 0, 5),
            "invalid_repeat_count")
    require(type(header.get("controls")) is bool, "invalid_control_setting")
    require(integer(header.get("sample_timeout_ms"), 1000, 30000) and
            integer(header.get("media_bytes"), 1, 16 * 1024 * 1024), "invalid_fixture_bounds")
    require(type(header.get("media_sha256")) is str and
            re.fullmatch(r"[a-f0-9]{64}", header["media_sha256"]) is not None, "invalid_media_sha256")
    delays = header.get("provider_delay_ms")
    require(type(delays) is list and all(type(value) is int for value in delays) and
            delays == [60, 180, 120, 240] and type(header.get("native_delay_ms")) is int and
            header["native_delay_ms"] == 30, "invalid_fixture_delays")
    require(all(header.get(key) == value for key, value in SCOPES.items()), "invalid_fixture_scope")


def validate_sample(row, header, line):
    fixture, phase, warmup, iteration = (row.get(key) for key in ("fixture", "phase", "warmup", "iteration"))
    require(fixture in FIXTURES and phase in PHASES + tuple("control_" + c for c in CONTROLS),
            "invalid_sample_label", line)
    require(type(warmup) is bool and integer(iteration), "invalid_sample_index", line)
    require(row.get("validated") is True, "sample_not_validated", line)
    require(all(integer(row.get(key)) for key in COUNT_FIELDS), "invalid_sample_count", line)
    for name in ("stream_calls", "meta_calls"):
        values = row.get(name)
        require(type(values) is list and len(values) == 4 and all(integer(v) for v in values),
                "invalid_provider_calls", line)
    for name in TIMINGS:
        value = row.get(name)
        # Compare bounds before isfinite(), which can overflow on huge Python ints.
        require(type(value) in (int, float) and -1 <= value <= header["sample_timeout_ms"] and
                math.isfinite(value),
                "invalid_sample_timing", line)
    require(row["duplicates"] == 0, "unexpected_source_counts", line)
    require(row["meta_calls"] == expected_meta_calls(header["retry"], phase),
            "metadata_call_expectation_failed", line)
    require(row["search_complete_ms"] >= 0, "missing_completion", line)
    recovery = phase == "recovery"
    calls = ([0, 0, 0, 0] if phase == "warm" else
             [0, 0, 0, 1] if recovery and header["retry"] == "selective" else [1, 1, 1, 1])
    require(row["stream_calls"] == calls, "provider_call_expectation_failed", line)
    require(row["retained_initial_count"] == (2 if recovery else 0), "invalid_retained_count", line)
    require(row["retained_min_count"] <= row["retained_initial_count"], "invalid_retained_count", line)
    if recovery and header["retry"] == "selective":
        require(row["retained_min_count"] == 2, "retained_sources_lost", line)
    if phase in PHASES:
        require(row.get("status") == "ok" and row.get("search_status") == "sources" and
                row.get("resolution_status") == "ok" and row.get("playback_status") == "first_frame",
                "startup_not_successful", line)
        require(row["first_selector_calls"] == 1 and row["recovery_selector_calls"] == int(recovery),
                "unexpected_selector_work", line)
        require(row["search_error_events"] == 0, "unexpected_search_error", line)
        require(row["source_count"] == 3 and row["native_calls"] == (0 if phase == "warm" else 1) and
                row["provider_error_responses"] == 0, "unexpected_startup_counts", line)
        require(row["provider_empty_responses"] == (1 if sum(calls) == 4 else 0) and
                row["raw_streams_returned"] == (0 if phase == "warm" else 1 if sum(calls) == 1 else 3),
                "unexpected_provider_outcomes", line)
        require(row["byte_transport_opens"] > 0 and row["byte_transport_bytes"] > 0 and
                row["surface_images"] > 0 and row["rendered_frames"] > 0, "missing_rendered_output", line)
        require(0 <= row["first_selectable_ms"] <= row["resolution_ms"] <= row["first_frame_ms"] and
                row["search_complete_ms"] >= row["first_selectable_ms"], "unordered_startup_events", line)
        require((row["first_selectable_ms"] <= row["first_recovered_ms"] <=
                 min(row["resolution_ms"], row["search_complete_ms"])) if recovery else
                row["first_recovered_ms"] == -1, "invalid_recovery_timing", line)
    else:
        control = phase[len("control_"):]
        require(fixture == "movie" and header["controls"], "unexpected_control", line)
        require(row.get("status") == control and row.get("search_status") == control and
                row.get("resolution_status") == "not_attempted" and row.get("playback_status") == "not_attempted",
                "control_outcome_failed", line)
        require(row["first_selector_calls"] == 0 and row["recovery_selector_calls"] == 0,
                "unexpected_selector_work", line)
        require(all(row[key] == 0 for key in ("source_count", "native_calls", "byte_transport_opens",
                "byte_transport_bytes", "surface_images", "rendered_frames")), "control_started_playback", line)
        expected = {"no_matches": (0, 4, 0), "hidden_results": (0, 1, 3), "provider_error": (4, 0, 0)}[control]
        require(tuple(row[key] for key in ("provider_error_responses", "provider_empty_responses",
                "raw_streams_returned")) == expected, "control_provider_outcome_failed", line)
        require(all(row[key] == -1 for key in TIMINGS if key != "search_complete_ms"),
                "control_has_startup_timing", line)
    return fixture, phase, warmup, iteration


def load_run(path):
    try:
        with Path(path).open("rb") as source:
            data = source.read(MAX_INPUT_BYTES + 1)
    except (OSError, ValueError, TypeError):
        raise InvalidReport("input_unreadable") from None
    require(0 < len(data) <= MAX_INPUT_BYTES, "invalid_input_size")
    try:
        lines = data.decode("utf-8").splitlines()
    except UnicodeError:
        raise InvalidReport("invalid_utf8") from None
    require(len(lines) <= MAX_RECORDS, "invalid_record_count")
    rows = []
    for line, text in enumerate(lines, 1):
        require(bool(text.strip()), "blank_record", line)
        check_json_depth(text, line)
        try:
            row = json.loads(text, object_pairs_hook=pairs_without_duplicates,
                             parse_int=json_integer, parse_float=json_float, parse_constant=reject_json_constant)
        except InvalidReport as error:
            raise InvalidReport(error.code, line) from None
        except RecursionError:
            raise InvalidReport("invalid_json_nesting", line) from None
        except (ValueError, TypeError, OverflowError):
            raise InvalidReport("invalid_json", line) from None
        require(type(row) is dict, "invalid_record", line)
        rows.append(row)
    try:
        return validate_run(rows, data)
    except InvalidReport as error:
        error.failure_counts = observed_failures(rows)
        raise


def validate_run(rows, data):
    require(len(rows) >= 3, "incomplete_run")
    header, summary = rows[0], rows[-1]
    validate_header(header)
    expected = expected_keys(header)
    require(summary.get("record") == "summary" and summary.get("validated") is True and
            integer(summary.get("invalid_samples"), 0, 0) and integer(summary.get("samples")) and
            summary["samples"] == len(expected), "incomplete_summary")
    seen, measured = set(), []
    for line, row in enumerate(rows[1:-1], 2):
        require(row.get("record") == "sample", "unexpected_record_type", line)
        key = validate_sample(row, header, line)
        require(key in expected, "unexpected_sample_index", line)
        require(key not in seen, "duplicate_sample", line)
        seen.add(key)
        if not row["warmup"]:
            measured.append(row)
    require(seen == expected, "incomplete_samples")
    return header, measured, hashlib.sha256(data).digest()


def distribution(values):
    values = sorted(values)
    if not values:
        return {"samples": 0, "median": None, "p95": None}
    return {"samples": len(values), "median": round(statistics.median(values), 6),
            "p95": round(values[math.ceil(0.95 * len(values)) - 1], 6)}


def aggregate(rows):
    timings = {name: distribution(row[name] for row in rows if row[name] >= 0) for name in TIMINGS}
    # Compute paired intervals before taking percentiles. Recovery deliberately
    # plays the new source, even when a retained result was usable much earlier.
    played = [row for row in rows if row["phase"] in PHASES]
    timings["selection_to_link_ms"] = distribution(
        row["resolution_ms"] - (row["first_recovered_ms"] if row["phase"] == "recovery"
                                else row["first_selectable_ms"]) for row in played)
    timings["link_to_frame_ms"] = distribution(
        row["first_frame_ms"] - row["resolution_ms"] for row in played)
    return {
        "samples": len(rows),
        "status_counts": dict(sorted(Counter(row["status"] for row in rows).items())),
        "selection_calls": {"first_result": sum(row["first_selector_calls"] for row in rows),
                            "recovered_result": sum(row["recovery_selector_calls"] for row in rows)},
        "search_error_events": sum(row["search_error_events"] for row in rows),
        "timings": timings,
        "calls": {
            "streams": sum(sum(row["stream_calls"]) for row in rows),
            "streams_by_provider": [sum(row["stream_calls"][i] for row in rows) for i in range(4)],
            "metadata": sum(sum(row["meta_calls"]) for row in rows),
            "metadata_by_provider": [sum(row["meta_calls"][i] for row in rows) for i in range(4)],
            "native": sum(row["native_calls"] for row in rows),
            "successful_empty_responses": sum(row["provider_empty_responses"] for row in rows),
            "error_responses": sum(row["provider_error_responses"] for row in rows),
            "raw_streams_returned": sum(row["raw_streams_returned"] for row in rows),
        },
    }


def summarize(paths):
    runs, errors, fingerprints, failed_inputs = [], [], set(), []
    matching = None
    retry_modes = {}
    for index, path in enumerate(paths, 1):
        try:
            header, rows, fingerprint = load_run(path)
            require(fingerprint not in fingerprints, "duplicate_run")
            fingerprints.add(fingerprint)
            configuration = tuple(header[key] for key in ("repeats", "warmups", "controls", "sample_timeout_ms", "media_bytes", "media_sha256"))
            require(matching is None or configuration[-1] == matching[-1], "mismatched_media_sha256")
            require(matching is None or configuration == matching, "mismatched_run_configuration")
            require(retry_modes.setdefault(header["revision"], header["retry"]) == header["retry"],
                    "mixed_retry_modes")
            matching = configuration
            runs.append((header, rows))
        except InvalidReport as error:
            errors.append({"input": index, "line": error.line, "code": error.code})
            if error.failure_counts and error.failure_counts["samples"]:
                failed_inputs.append({"input": index, **error.failure_counts})
        except (OverflowError, ValueError, TypeError, RecursionError):
            # Keep the CLI fail-closed if a malformed structure reaches a later
            # validator. Never include exception text or provider input.
            errors.append({"input": index, "line": 0, "code": "invalid_input_structure"})
    if errors or not runs:
        result = {"valid": False, "errors": errors or [{"input": 0, "line": 0, "code": "no_inputs"}]}
        if failed_inputs:
            result["observed_failures_by_input"] = failed_inputs
            result["failure_counts_warmups_excluded"] = True
        return result
    result = {"valid": True, "schema": SCHEMA, "units": {"timings": "milliseconds", "calls": "count"},
              "p95_method": "nearest_rank", "warmups_excluded": True,
              "media_sha256": runs[0][0]["media_sha256"], "revisions": {}}
    for revision in ("baseline", "candidate"):
        selected = [(header, rows) for header, rows in runs if header["revision"] == revision]
        if not selected:
            continue
        rows = [row for _, samples in selected for row in samples]
        grouped, by_phase = defaultdict(list), defaultdict(list)
        for row in rows:
            grouped[row["fixture"], row["phase"]].append(row)
            by_phase[row["phase"]].append(row)
        result["revisions"][revision] = {
            "runs": len(selected), "measured_samples": len(rows),
            "retry": selected[0][0]["retry"],
            "groups": [{"fixture": fixture, "phase": phase, **aggregate(samples)}
                       for (fixture, phase), samples in sorted(grouped.items())],
            "aggregate_across_fixtures": [{"phase": phase, **aggregate(samples)}
                                          for phase, samples in sorted(by_phase.items())],
            "successful_source_branches": aggregate([row for row in rows if row["phase"] in PHASES]),
            "controls": {control: aggregate([row for row in rows if row["phase"] == "control_" + control])
                         for control in CONTROLS},
        }
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("runs", nargs="+", type=Path, help="Complete benchmark JSONL files")
    args = parser.parse_args(argv)
    result = summarize(args.runs)
    json.dump(result, sys.stdout, indent=2, allow_nan=False)
    sys.stdout.write("\n")
    return 0 if result["valid"] else 2


if __name__ == "__main__":
    raise SystemExit(main())
