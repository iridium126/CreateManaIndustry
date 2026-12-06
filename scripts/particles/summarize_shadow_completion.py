"""Summarize isolated candidate stages; deliberately does not issue production qualification."""
import argparse
import csv
import json
import statistics
from collections import defaultdict
from pathlib import Path

ROOT = Path("build/shadow-completion")
median = statistics.median


def summarize(kind, filename, keys, a, b, *, root, first_process):
    reports = []
    samples = []
    for process in range(first_process, first_process + 3):
        path = root / f"{kind}-{process}" / filename
        samples.append({"path": str(path)})
        cells = defaultdict(lambda: defaultdict(list))
        with path.open(encoding="utf-8", newline="") as stream:
            for row in csv.DictReader(stream):
                cells[tuple(row[k] for k in keys)][row["comparison"]].append(row)
        if not cells:
            raise ValueError(f"No paired measurements in {path}")
        for key, comparisons in sorted(cells.items()):
            aa, ab = comparisons["AA"], comparisons["AB"]
            if len(aa) != 64 or len(ab) != 64:
                raise ValueError(f"Incomplete paired cell {path} {key}")
            baseline = median([float(r[a]) for r in ab])
            candidate = median([float(r[b]) for r in ab])
            noise = abs(median([float(r[b]) - float(r[a]) for r in aa]))
            threshold = max(baseline * .005, .002, noise)
            reports.append(dict(process=process, cell=dict(zip(keys, key)), baseline_ms=baseline,
                                candidate_ms=candidate, delta_ms=candidate-baseline, aa_bias_ms=noise,
                                gate_ms=threshold, stage_regression=candidate-baseline > threshold))
    return dict(samples=samples, cells=reports,
                decision="NOT QUALIFIED: isolated stages only; full production chain and pack raster measurements required")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("first_process", nargs="?", type=int, default=0)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--include-historical-depth", action="store_true",
                        help="read separately archived depth outputs; no current task generates them")
    args = parser.parse_args()
    source = dict(root=args.root, first_process=args.first_process)
    fields = ["count", "mode", "variant"]
    report = {
        "inputs_gpu": summarize("inputs", "samples.csv", fields, "a_gpu_ms", "b_gpu_ms", **source),
        "inputs_cpu": summarize("inputs", "samples.csv", fields, "a_cpu_ms", "b_cpu_ms", **source),
    }
    if args.include_historical_depth:
        report["native_depth_collect"] = summarize(
            "depth", "native-depth-collect.csv", ["count", "size"], "baseline_ms", "candidate_ms", **source)
    (args.root / "summary.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for name, section in report.items():
        print(name, len(section["cells"]), "process/cells;", section["decision"])


if __name__ == "__main__":
    main()
