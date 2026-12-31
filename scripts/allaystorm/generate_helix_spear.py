"""Build one reusable double-strand spear, with mirrored 256-seat arms."""
import argparse
import math
from pathlib import Path
import random
import struct


def generate():
    rng = random.Random(0xA11A7)
    spacing = 1.43
    cells = {}
    strand = []

    def free(p):
        i, j, k = (math.floor(v / spacing) for v in p)
        return all(math.dist(p, other) >= spacing
                   for a in range(i - 1, i + 2)
                   for b in range(j - 1, j + 2)
                   for c in range(k - 1, k + 2)
                   for other in cells.get((a, b, c), ()))

    for attempt in range(1_000_000):
        # q increases towards the tip. Keep the tip on the interception line.
        u = 0 if attempt == 0 else rng.random() ** .49
        envelope = .9 + 8.35 * u
        theta = math.tau * .75 * u
        radius = .76 if attempt == 0 else envelope * .56
        sigma = 0 if attempt == 0 else .24 * envelope
        y = rng.gauss(radius * math.cos(theta), sigma)
        z = rng.gauss(radius * math.sin(theta), sigma)
        if not spacing / 2 <= math.hypot(y, z) <= envelope:
            continue
        pair = [(30 * (1 - u), sign * y, sign * z) for sign in (1, -1)]
        if not all(map(free, pair)):
            continue
        strand.append(pair[0])
        for p in pair:
            key = tuple(math.floor(v / spacing) for v in p)
            cells.setdefault(key, []).append(p)
        if len(strand) == 256:
            strand.sort(reverse=True)
            return strand + [(q, -y, -z) for q, y, z in strand]
    raise RuntimeError("Spear packing exhausted")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    output = parser.parse_args().output
    points = generate()
    data = struct.pack(">ii", 2, len(points)) + b"".join(struct.pack(">fff", *p) for p in points)
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_bytes(data)
    print(output, len(points), len(data))
