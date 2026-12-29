"""Turns the example places in <server folder>/tour.txt into a data pack: /function tour:menu shows them, a click goes there."""
import json, pathlib, re, shutil, sys

NAMES = {
    'village with': 'Village with the most roads', 'fork': 'Fork', 'sharpest turn': 'Sharpest turn out of a village (steep hill ahead)', 'tallest climb': 'Steepest climb', 'deepest cut': 'Deepest cut',
    'highest fill': 'Deepest hole crossed', 'longest plank deck': 'Longest plank deck', 'road stops at ford': 'Stops at a small water (ford comes in milestone 5)',
    'road stops at ferry': 'Stops at wide water (ferry dock comes in milestone 5)', 'road stops at ice': 'Stops at ice',
    'road stops at gap': 'Stops at the edge of a jungle or swamp',
}
server = pathlib.Path(sys.argv[1])
pack = server / 'world/datapacks/tour'
shutil.rmtree(pack, ignore_errors=True)
functions = pack / 'data/tour/function'
functions.mkdir(parents=True)
# 121.0 is the data pack version of Minecraft 26.3.
version = {'pack': {'description': 'Minebahn road examples', 'min_format': [121, 0], 'max_format': [121, 0]}}
(pack / 'pack.mcmeta').write_text(json.dumps(version))

menu = [{'text': '\nMinebahn examples (click one, or /function tour:menu to see this again)', 'color': 'gold'}]
for i, line in enumerate((server / 'tour.txt').read_text().splitlines(), 1):
    what = line.removeprefix('tour: ').split(' | ')[0]
    name = next((n for k, n in NAMES.items() if what.startswith(k)), None) or 'Road in ' + re.sub(r'biome (\w+).*', r'\1', what)
    (functions / f'go{i}.mcfunction').write_text(re.search(r'/(tp @s .*)', line).group(1) + '\n')
    menu.append({'text': f'\n {i}. {name}', 'color': 'aqua', 'click_event': {'action': 'run_command', 'command': f'/function tour:go{i}'}})
(functions / 'menu.mcfunction').write_text('tellraw @s ' + json.dumps(menu) + '\n')
print(len(menu) - 1, 'examples')
