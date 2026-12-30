"""Paired GPU savings and raw attachment differences for StormVariantProbe."""
import csv
import json
import sys
from pathlib import Path
from statistics import median, quantiles


def read(path):
    with path.open(encoding="utf8") as file:
        return list(csv.DictReader(file))


root = Path(sys.argv[1])
results = []
for options in sorted(root.glob("options-*.json")):
    folder = root / options.stem[8:]
    pack = json.loads(options.read_text(encoding="utf8"))["pack"]
    for scene in ("spread", "dense"):
        samples = {}
        for row in read(folder / f"{scene}.csv"):
            group = samples.setdefault(row["mode"], {})
            if row["sample"] in group:
                raise ValueError("Duplicate sample")
            group[row["sample"]] = int(row["ns"]) / 1e6
        motion = read(folder / f"{scene}-motion.csv")
        base = samples.pop("base")
        baseline = median(base.values())
        for mode, times in sorted(samples.items()):
            frames = [row for row in motion if row["mode"] == mode]
            if times.keys() != base.keys() or [int(r["frame"]) for r in frames] != list(range(6)):
                raise ValueError("Incomplete samples")
            savings = [base[k] - times[k] for k in base]
            lo, _, hi = quantiles(savings, n=4, method="inclusive")
            covered = sum(int(r["covered"]) for r in frames)
            moving = [r for r in frames if int(r["frame"]) not in (0, 3)]
            result = dict(pack=pack, scene=scene, mode=mode, pairs=len(base),
                          base_ms=round(baseline, 4), candidate_ms=round(median(times.values()), 4),
                          saving_ms=round(median(savings), 4), saving_pct=round(100*median(savings)/baseline, 3),
                          wins=sum(s > 0 for s in savings), p25_ms=round(lo, 4), p75_ms=round(hi, 4),
                          depth_diff=sum(int(r["depth_diff"]) for r in frames),
                          over1_pct=round(100*sum(int(r["above_1_255"]) for r in frames)/covered, 6),
                          over8_pct=round(100*sum(int(r["above_8_255"]) for r in frames)/covered, 6),
                          max_delta=max(float(r["max_delta"]) for r in frames),
                          temporal_pct=round(100*sum(int(r["temporal_above_1_255"]) for r in moving)
                                             / sum(int(r["covered"]) for r in moving), 6))
            results.append(result)
if not results:
    raise SystemExit("No variant samples")
with (root / "summary.csv").open("w", newline="") as file:
    writer = csv.DictWriter(file, fieldnames=results[0])
    writer.writeheader()
    writer.writerows(results)
