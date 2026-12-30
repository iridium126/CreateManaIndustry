"""Aggregate only counter/timing pairs produced by StormFragmentProbe."""
import csv
import json
from pathlib import Path
from statistics import median, quantiles
import sys

root = Path(sys.argv[1] if len(sys.argv)>1 else 'build/benchmarks/storm-fragments')
results = []
mip_results = []
segments = ('body', 'carrier', 'ghost')
for path in sorted(root.glob('*/times.csv')):
    folder = path.parent
    meta = json.loads((root / f'options-{folder.name}.json').read_text(encoding='utf8'))
    with path.open() as f:
        times = list(csv.DictReader(f))
    with (folder/'counters.csv').open() as f:
        counters = list(csv.DictReader(f))
    if (folder/'mips.csv').exists():
        with (folder/'mips.csv').open() as f:
            mips = list(csv.DictReader(f))
        for scene in ('spread','dense'):
            by_mode = {r['mode']:r for r in mips if r['scene']==scene}
            ref = by_mode['native']
            for mode in ('native','base','weighted'):
                r = by_mode[mode]
                def change(key):
                    return round(100*(float(r[key])/float(ref[key])-1),3)
                mip_results.append(dict(pack=meta['pack'],**r,coverage_pct_change=change('pixels'),
                                        alpha_pct_change=change('alpha_sum'),rgb_per_alpha_pct_change=change('rgb_per_alpha')))
    for scene in ('spread', 'dense'):
        samples = {}
        for row in times:
            if row['scene'] != scene:
                continue
            t = [float(row[k+'_us']) / 1000 for k in segments]
            samples.setdefault(row['mode'], {})[int(row['sample'])] = [*t, sum(t)]
        if not {'native','aa','alpha','cut','flat','base','ghostBase'} <= samples.keys():
            raise ValueError(f'Incomplete or old run: {path} {scene}')
        native = samples['native']
        if len(native)<2 or any(s.keys()!=native.keys() for s in samples.values()):
            raise ValueError(f'Unpaired samples: {path} {scene}')
        stat = {(r['mode'], r['segment']):r for r in counters if r['scene']==scene}
        for segment in (*segments, 'all'):
            col = (*segments,'all').index(segment)
            def total(mode,key):
                if segment=='all' and key=='unique':
                    return int(stat[mode,'union'][key])
                return sum(int(stat[mode,k][key]) for k in (segments if segment=='all' else [segment]))
            def diff(a,b):
                if a not in samples or b not in samples:
                    return ''
                return round(median(samples[a][i][col]-samples[b][i][col] for i in native),4)
            def ms(mode):
                return round(median(v[col] for v in samples[mode].values()),4)
            calls = total('native','invocations')
            passed = total('native','depth_pass')
            pixels = total('native','unique')
            assert calls and passed >= pixels
            # A discard-free replay covers the union of rasterized surfaces, including holes.
            # Per-segment flat depth depends on earlier draws, so only use the combined union.
            raster = total('flat','unique') if segment=='all' else None
            if raster:
                assert pixels<=raster<=calls
            for mode in ('alpha','cut'):
                if total(mode,'unique')!=pixels or total(mode,'depth_pass')!=passed:
                    raise ValueError(f'Coverage changed in {path}: {scene} {segment} {mode}')
            def deciles(values):
                d = quantiles(values,n=10,method='inclusive')
                return round(d[0],4),round(d[-1],4)
            low,high = deciles(v[col] for v in native.values())
            noise = deciles(abs(native[i][col]-samples['aa'][i][col]) for i in native)[1]
            results.append(dict(pack=meta['pack'],scene=scene,segment=segment,n=len(native),
                native_ms=ms('native'),aa_delta=diff('native','aa'),
                flat_ms=ms('flat'),alpha_ms=ms('alpha'),native_minus_alpha=diff('native','alpha'),
                shadow_delta=diff('native','shadow'),rest_light_delta=diff('shadow','light'),
                material_output_delta=diff('light','tex'),texture_cut_delta=diff('tex','flat'),
                native_minus_flat=diff('native','flat'),ghost_off_delta=diff('native','ghostBase'),
                all_off_delta=diff('native','base'),calls=calls,alpha_pass=total('native','alpha_pass'),
                passed=passed,pixels=pixels,raster_union=raster,
                repeat_pct=round(100*(1-raster/calls),2) if raster else '',
                rewrite_pct=round(100*(1-pixels/passed),2) if passed else '',
                ghost_off_pixels=total('ghostBase','unique'),all_off_pixels=total('base','unique'),
                native_p10=low,native_p90=high,aa_abs_p90=noise,cut_ms=ms('cut'),
                cut_minus_flat=diff('cut','flat'),native_minus_cut=diff('native','cut'),
                source=folder.name,options=meta['hash']))
if not results:
    raise SystemExit('No measurements')
for filename, rows in [('summary.csv',results),('mip-summary.csv',mip_results)]:
    if rows:
        with (root/filename).open('w',newline='') as f:
            w=csv.DictWriter(f,fieldnames=rows[0].keys())
            w.writeheader()
            w.writerows(rows)
for r in results:
    if r['segment']=='all':
        print(r['pack'][:9],r['scene'],*(r[k] for k in list(r)[4:16]),r['repeat_pct'],r['rewrite_pct'])
