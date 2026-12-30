import csv
import json
import sys
from pathlib import Path
from statistics import median, quantiles

root = Path(sys.argv[1])
results = []
for options in sorted(root.glob("options-*.json")):
    folder = root/options.stem[8:]
    pack = json.loads(options.read_text(encoding="utf8"))["pack"]
    for scene in ("spread", "dense"):
        applied = (folder/f"{scene}-applied.txt").read_text() == "true"
        samples = {"base": {}, "candidate": {}}
        with (folder/f"{scene}.csv").open() as data:
            for row in csv.DictReader(data):
                sample = int(row["sample"])
                group = samples[row["mode"]]
                if sample in group:
                    raise ValueError("Duplicate sample")
                group[sample] = [int(row[k+"_ns"])/1e6 for k in ("body","carrier","ghost")]
        a,b = samples.values()
        if not a or a.keys()!=b.keys():
            raise ValueError("Missing sample")
        times = [sum(x) for x in a.values()]
        savings = [sum(a[i])-sum(b[i]) for i in a]
        lo, _, hi = quantiles(savings, n=4, method="inclusive")
        result = dict(pack=pack, scene=scene, applied=applied, pairs=len(a),
                      p0_ms=round(median(times),4), p1_ms=round(median(map(sum,b.values())),4),
                      paired_ms=round(median(savings),4), paired_pct=round(100*median(savings)/median(times),2),
                      wins=sum(v>0 for v in savings), p25_ms=round(lo,4), p75_ms=round(hi,4))
        for j,name in enumerate(("body","carrier","ghost")):
            result[name+"_saving_ms"] = round(median(a[i][j]-b[i][j] for i in a),4)
        print(pack[:10],scene,*list(result.values())[2:])
        results.append(result)
if not results:
    raise SystemExit("No P1 results")
with (root/"summary.csv").open("w",newline="") as data:
    writer = csv.DictWriter(data, fieldnames=results[0])
    writer.writeheader()
    writer.writerows(results)
