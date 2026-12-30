"""Turns the example places in <server folder>/tour.txt into a data pack: /function tour:menu shows them, a click goes there."""
import json, pathlib, re, shutil, sys

NAMES = {
    'end of the road, sea': 'Beacon at the dock', 'next marker, sea': 'At a beacon, looking at the next beacon',
    'end of the road, ice': 'Beacon where the road stops at ice', 'next marker, ice': 'At a beacon on ice, looking at the next',
    'end of the road, jungle': 'Marker where the road stops at a jungle', 'next marker, jungle': 'At a jungle marker, looking at the next',
    'end of the road, swamp': 'Marker where the road stops at a swamp', 'next marker, swamp': 'At a swamp marker, looking at the next',
    'end of the road, mangrove': 'Marker where the road stops at a mangrove swamp', 'next marker, mangrove': 'At a mangrove marker, looking at the next',
    'village with': 'Village with the most roads', 'fork': 'Fork', 'sharpest turn': 'Sharpest turn out of a village (steep hill ahead)', 'tallest climb': 'Steepest climb', 'deepest cut': 'Deepest cut',
    'highest fill': 'Deepest hole crossed', 'longest plank deck': 'Longest plank deck',
    'widest ford': 'Widest ford', 'nearest ford': 'Ford close to spawn', 'village dock': 'Dock of a village at the ocean',
    'dock at a village street': 'Dock directly at a village street',
    'ferry dock, straight': 'Ferry dock, straight pier', 'ferry dock, with': 'Ferry dock with a wider end', 'road stops at ice': 'Snowy forest, where the road stops at ice',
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

lines = (server / 'tour.txt').read_text().splitlines()
lines.sort(key=lambda line: 0 if re.match(r'tour: (end of the road|next marker)', line) else 1 if 'snowy' in line else 2)
menu = [{'text': '\nMinebahn examples (click one, or /function tour:menu to see this again)', 'color': 'gold'}]
for i, line in enumerate(lines, 1):
    what = line.removeprefix('tour: ').split(' | ')[0]
    name = next((n for k, n in NAMES.items() if what.startswith(k)), None) or 'Road in ' + re.sub(r'biome (\w+).*', r'\1', what)
    (functions / f'go{i}.mcfunction').write_text(re.search(r'/(tp @s .*)', line).group(1) + '\n')
    menu.append({'text': f'\n {i}. {name}', 'color': 'aqua', 'click_event': {'action': 'run_command', 'command': f'/function tour:go{i}'}})
(functions / 'menu.mcfunction').write_text('tellraw @s ' + json.dumps(menu) + '\n')
print(len(menu) - 1, 'examples')
