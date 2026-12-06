"""Prepare the isolated Allay world preset, optionally with a Terralith source."""
import argparse
import json
from pathlib import Path
import zipfile

REPO = Path(__file__).resolve().parents[1]
ALLAY = REPO / 'src/main/resources/data/createmanaindustry/dimension/allay_dimension.json'


def prepare(terralith=None):
    mode = 'terralith' if terralith else 'vanilla'
    resources = REPO / 'build' / f'allvr-worldgen-test-resources-{mode}'
    run = REPO / 'build/gametest' / f'worldgen-{mode}'
    definition = json.loads(ALLAY.read_text(encoding='utf-8'))
    # NeoForge evaluates these at the standalone dimension resource's load boundary.
    allay = {key: definition[key] for key in ('type', 'generator')}
    if terralith:
        pack = terralith.resolve()
        generator = json.loads((pack / 'data/minecraft/dimension/overworld.json').read_text(encoding='utf-8'))['generator']
        if generator.pop('type', None) != 'minecraft:noise' or not {'biome_source', 'settings'} <= generator.keys():
            raise ValueError('Terralith Overworld must supply a noise generator with biome_source and settings')
        # Replace the outer-island source only; central Allay chunks retain their production settings.
        allay['generator']['terrain'] = generator
        archive = run / 'world/datapacks/terralith.zip'
        archive.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as output:
            for path in sorted(pack.rglob('*')):
                if path.is_file():
                    output.write(path, path.relative_to(pack))
    flat = {'type': 'minecraft:overworld', 'generator': {'type': 'minecraft:flat', 'settings': {
        'layers': [{'height': 1, 'block': 'minecraft:bedrock'}],
        'biome': 'minecraft:plains', 'structure_overrides': []}}}
    preset = resources / 'data/minecraft/worldgen/world_preset/flat.json'
    preset.parent.mkdir(parents=True, exist_ok=True)
    preset.write_text(json.dumps({'dimensions': {
        'minecraft:overworld': flat, 'createmanaindustry:allay_dimension': allay}}) + '\n', encoding='utf-8')
    print(f'Prepared {mode} resources: {resources}; GameTest directory: {run}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--terralith', type=Path, help='Path to an extracted Terralith datapack')
    prepare(parser.parse_args().terralith)
