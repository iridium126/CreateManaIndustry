"""Summarize matched no-tint P2 runs with the body sort forced off/on."""
import csv
import json
import sys
from pathlib import Path
from statistics import median, quantiles


def read(path):
    with path.open(encoding="utf8") as file:
        return list(csv.DictReader(file))


def summarize(folder, pack):
    for path in sorted(folder.glob("*-[0-9]*.csv")):
        if path.stem.endswith("-motion"):
            continue
        scene, count = path.stem.split("-")
        samples = {}
        for row in read(path):
            times = samples.setdefault(row["mode"], {})
            index = int(row["sample"])
            if index in times:
                raise ValueError(f"Duplicate sample {path}")
            times[index] = int(row["ns"]) / 1e6
        base = samples.pop("base")
        baseline = median(base.values())
        motion = path.with_name(path.stem + "-motion.csv")
        frames = read(motion) if motion.exists() else []
        for mode, times in sorted(samples.items()):
            if times.keys() != base.keys() or set(base) != set(range(len(base))):
                raise ValueError(f"Incomplete samples {path}")
            savings = [base[k] - times[k] for k in base]
            lo, _, hi = quantiles(savings, n=4, method="inclusive")
            _, group, scale, order = mode.split("-")
            result = dict(pack=pack, scene=scene, count=int(count), group=int(group),
                          scale=int(scale), order=order, pairs=len(base),
                          base_ms=round(baseline, 5), sorted_ms=round(median(times.values()), 5),
                          saving_ms=round(median(savings), 5),
                          saving_pct=round(100 * median(savings) / baseline, 3),
                          wins=sum(s > 0 for s in savings), p25_ms=round(lo, 5), p75_ms=round(hi, 5))
            # Direct matched comparisons, independent of the unsorted baseline's timing noise.
            for label, ref in (("row", f"tile-{group}-{scale}-row"), ("p2", "tile-1024-16-row")):
                result["vs_" + label + "_pct"] = ""
                if ref in samples:
                    other = samples[ref]
                    delta = median(other[k] - times[k] for k in base)
                    result["vs_" + label + "_pct"] = round(100 * delta / median(other.values()), 3)
            if frames:
                selected = [r for r in frames if r["mode"] == mode]
                if [int(r["frame"]) for r in selected] != list(range(6)):
                    raise ValueError(f"Missing motion frames {path}")
                for field in ("depth_diff", "above_1_255", "above_8_255", "temporal_above_1_255"):
                    result["max_" + field] = max(int(r[field]) for r in selected)
            yield result


root = Path(sys.argv[1])
rows = []
for options in sorted(root.glob("options-*.json")):
    folder = root / options.stem[8:]
    rows.extend(summarize(folder, json.loads(options.read_text(encoding="utf8"))["pack"]))
if not rows:
    raise ValueError("No tile measurements")
keys = {(r["pack"], r["scene"], r["count"], r["group"], r["scale"], r["order"]) for r in rows}
expected = (len(set(r["pack"] for r in rows)) * 2 * len(set(r["count"] for r in rows))
            * len(set((r["group"], r["scale"], r["order"]) for r in rows)))
if (len(keys) != expected or len(rows) != expected or len(set(r["pairs"] for r in rows)) != 1
        or len(set(tuple(r) for r in rows)) != 1):
    raise ValueError("Missing, mixed or duplicate comparisons")
with (root / "summary.csv").open("w", newline="", encoding="utf8") as file:
    writer = csv.DictWriter(file, fieldnames=list(rows[0]))
    writer.writeheader()
    writer.writerows(rows)
print(len(rows), "comparisons across", len(set(r["pack"] for r in rows)), "packs")
for n in sorted(set(r["count"] for r in rows)):
    groups = {}
    for r in rows:
        if r["count"] == n:
            groups.setdefault((r["group"], r["scale"], r["order"]), []).append(r["saving_pct"])
    ranked = sorted(groups.items(), key=lambda item: min(item[1]), reverse=True)
    print(n, "best worst-case", ranked[0][0], round(min(ranked[0][1]), 2),
          "most positive cases", max(sum(v > 0 for v in values) for values in groups.values()),
          "/", len(ranked[0][1]))
