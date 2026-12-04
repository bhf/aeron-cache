#!/usr/bin/env python3
"""Collate per-module JaCoCo XML reports into a single coverage.json for the dashboard.

JaCoCo writes one XML report per module at:
    <module>/build/reports/jacoco/<reportTask>/<reportTask>.xml
Each report carries <counter> elements at report, package and class level for the
counter types INSTRUCTION, BRANCH, LINE, COMPLEXITY, METHOD and CLASS.

This script walks the build tree, parses every report, and emits:
  - a coverage.json with overall totals, per-module totals and per-class rows
    (the stable contract consumed by aeron-cache-site), and
  - optionally a GitHub-flavoured Markdown table (for the Actions run summary).

The input XML is this build's own trusted output. Usage:

    coverage-summary.py --root . --out coverage/coverage.json [--md summary.md]
                        [--commit SHA] [--ref REF] [--scope unit]
"""
from __future__ import annotations

import argparse
import datetime as _dt
import glob
import json
import os
import sys
import xml.etree.ElementTree as ET

SCHEMA_VERSION = 1
COUNTER_TYPES = ["INSTRUCTION", "BRANCH", "LINE", "COMPLEXITY", "METHOD", "CLASS"]


def pct(covered: int, missed: int) -> float | None:
    total = covered + missed
    if total == 0:
        return None
    return round(100.0 * covered / total, 2)


def counters_of(element: ET.Element) -> dict:
    """Return {type: {covered, missed, pct}} for the direct <counter> children."""
    out: dict[str, dict] = {}
    for counter in element.findall("counter"):
        ctype = counter.get("type", "")
        if ctype not in COUNTER_TYPES:
            continue
        covered = int(counter.get("covered", "0"))
        missed = int(counter.get("missed", "0"))
        out[ctype] = {"covered": covered, "missed": missed, "pct": pct(covered, missed)}
    return out


def module_from_path(root: str, xml_path: str) -> tuple[str, str]:
    """Derive (gradlePath, dirPath) from a .../build/reports/jacoco/... file path."""
    rel = os.path.relpath(xml_path, root)
    parts = rel.split(os.sep)
    try:
        build_idx = parts.index("build")
    except ValueError:
        build_idx = len(parts) - 1
    module_dir = os.sep.join(parts[:build_idx]) or "."
    gradle_path = ":" + ":".join(parts[:build_idx]) if build_idx else ":"
    return gradle_path, module_dir


def parse_report(xml_path: str) -> dict | None:
    try:
        tree = ET.parse(xml_path)
    except ET.ParseError as exc:
        print(f"  ! skipping unparseable report {xml_path}: {exc}", file=sys.stderr)
        return None
    report = tree.getroot()

    classes: list[dict] = []
    for package in report.findall("package"):
        pkg_name = package.get("name", "")
        for cls in package.findall("class"):
            cls_name = cls.get("name", "")
            classes.append(
                {
                    "name": cls_name.replace("/", "."),
                    "package": pkg_name.replace("/", "."),
                    "sourceFile": cls.get("sourcefilename"),
                    "counters": counters_of(cls),
                }
            )

    return {
        "reportName": report.get("name", ""),
        "totals": counters_of(report),  # report-level counters = module totals
        "classes": classes,
    }


def merge_counters(acc: dict, add: dict) -> None:
    for ctype, vals in add.items():
        bucket = acc.setdefault(ctype, {"covered": 0, "missed": 0, "pct": None})
        bucket["covered"] += vals["covered"]
        bucket["missed"] += vals["missed"]
    for ctype, bucket in acc.items():
        bucket["pct"] = pct(bucket["covered"], bucket["missed"])


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--root", default=".", help="repo root to scan")
    ap.add_argument("--out", default="coverage/coverage.json", help="output JSON path")
    ap.add_argument("--md", help="optional Markdown summary output path (e.g. $GITHUB_STEP_SUMMARY)")
    ap.add_argument("--commit", default=os.environ.get("GITHUB_SHA", ""))
    ap.add_argument("--ref", default=os.environ.get("GITHUB_REF_NAME", ""))
    ap.add_argument("--scope", default="unit", help="coverage scope label (unit|integration|all)")
    ap.add_argument(
        "--reports-subdir",
        default="jacoco",
        help="the build/reports/<subdir> directory to scan: 'jacoco' for unit reports, "
        "'jacoco-it' for the container integration reports",
    )
    args = ap.parse_args()

    root = os.path.abspath(args.root)
    pattern = os.path.join(root, "**", "build", "reports", args.reports_subdir, "**", "*.xml")
    xml_paths = sorted(set(glob.glob(pattern, recursive=True)))

    modules: list[dict] = []
    overall: dict = {}
    for xml_path in xml_paths:
        gradle_path, module_dir = module_from_path(root, xml_path)
        parsed = parse_report(xml_path)
        if parsed is None:
            continue
        # A module with tests but no covered classes still has a <report> with zeroed counters;
        # skip reports that carry no classes at all (e.g. a test-only module that ran nothing).
        if not parsed["classes"] and not parsed["totals"]:
            continue
        print(f"  + {gradle_path}: {len(parsed['classes'])} classes")
        modules.append(
            {
                "name": gradle_path,
                "path": module_dir,
                "totals": parsed["totals"],
                "classes": parsed["classes"],
            }
        )
        merge_counters(overall, parsed["totals"])

    modules.sort(key=lambda m: m["name"])

    summary = {
        "schemaVersion": SCHEMA_VERSION,
        "generatedAt": _dt.datetime.now(_dt.timezone.utc).isoformat(),
        "commit": args.commit,
        "ref": args.ref,
        "scope": args.scope,
        "totals": overall,
        "modules": modules,
    }

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(summary, fh, indent=2)
        fh.write("\n")
    print(f"wrote {args.out} ({len(modules)} modules)")

    if args.md:
        write_markdown(args.md, summary)

    return 0


def pct_cell(counters: dict, ctype: str) -> str:
    c = counters.get(ctype)
    if not c or c["pct"] is None:
        return "—"
    return f"{c['pct']:.1f}%"


def covered_missed(counters: dict, ctype: str) -> str:
    c = counters.get(ctype)
    if not c:
        return "—"
    return f"{c['covered']}/{c['covered'] + c['missed']}"


def write_markdown(path: str, summary: dict) -> None:
    totals = summary["totals"]
    heading = {
        "unit": "Unit-test coverage",
        "integration": "Integration coverage",
        "combined": "Combined coverage (unit + integration)",
    }.get(summary["scope"], f"{summary['scope'].capitalize()} coverage")
    lines = [
        f"## {heading}",
        "",
        f"**Overall line coverage: {pct_cell(totals, 'LINE')}** · scope: `{summary['scope']}`",
        "",
        "| Module | Line | Branch | Lines (cov/total) |",
        "| --- | ---: | ---: | ---: |",
    ]
    for m in summary["modules"]:
        t = m["totals"]
        lines.append(
            f"| `{m['name']}` | {pct_cell(t, 'LINE')} | "
            f"{pct_cell(t, 'BRANCH')} | {covered_missed(t, 'LINE')} |"
        )
    with open(path, "a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    print(f"wrote Markdown summary to {path}")


if __name__ == "__main__":
    raise SystemExit(main())
