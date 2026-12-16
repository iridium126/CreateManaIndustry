"""Compare two client logs (-Dcmi.storm.probes=0,1,2) or two native --probe-trace CSVs."""
import argparse
import math
from pathlib import Path


def read(path):
    samples = {}
    with path.open(encoding="utf-8", errors="replace") as source:
        for line in source:
            if "STORM_PROBE," in line:
                dim, epoch, tick, member, x, y, z = line.split("STORM_PROBE,", 1)[1].strip().split(",")
            elif path.suffix == ".csv" and line[:1].isdigit():
                tick, member, x, y, z, *_ = line.split(",")
                dim, epoch = "fixture", "0"
            else:
                continue
            key = dim, epoch, int(tick), int(member)
            point = float(x), float(y), float(z)
            if not all(map(math.isfinite, point)):
                raise ValueError(f"Nonfinite sample {key} in {path}")
            samples[key] = point
    return samples


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", type=Path, nargs=2)
    parser.add_argument("--max-p95", type=float)
    parser.add_argument("--strict", action="store_true", help="Require identical coverage")
    args = parser.parse_args()
    a, b = map(read, args.files)
    common = a.keys() & b.keys()
    print(f"matched={len(common)} left_only={len(a)-len(common)} right_only={len(b)-len(common)}")
    if not common:
        raise SystemExit("No matching dimension, epoch, tick and member")
    errors = sorted((math.dist(a[key], b[key]), key) for key in common)
    p95 = errors[math.ceil(.95 * len(errors)) - 1][0]
    print(f"p50={errors[(len(errors)-1)//2][0]:.6f} p95={p95:.6f} max={errors[-1][0]:.6f} worst={errors[-1][1]}")
    if args.strict and a.keys() != b.keys() or args.max_p95 is not None and p95 > args.max_p95:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
