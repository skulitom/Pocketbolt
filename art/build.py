"""Draws Pocketbolt's art with Pixelbolt (https://github.com/skulitom/Pixelbolt).

    python art/build.py            needs Node.js and Pillow

Writes the recipes next to this file, the sprite sheets into the app, the adaptive icon
as vectors, and the README images into docs/media. Set PIXELBOLT to a checkout to use it
instead of npx.
"""
import json
import os
import shutil
import subprocess
import tempfile

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
RES = os.path.join(ROOT, 'app', 'src', 'main', 'res')
MEDIA = os.path.join(ROOT, 'docs', 'media')
PIXELBOLT = (['node', os.path.join(os.environ['PIXELBOLT'], 'bin', 'pixelbolt.js')] if os.environ.get('PIXELBOLT')
             else [shutil.which('npx') or 'npx', '-y', 'pixelbolt@0.22.0'])

PALETTE = {
    'k': '#0b1613',  # outline
    'h': '#fff3bf', 'y': '#ffd35c', 'o': '#f2a33a', 'd': '#b4621f',  # bolt
    'e': '#14201c', 'w': '#ffffff', 'r': '#ff8f6b',  # face
    's': '#c4f7e0', 'g': '#5fd0a5', 'G': '#3fa983', 'D': '#237a60', 'i': '#103a2e',  # pocket
    'z': '#fff9e0', 'b': '#14201c', 'c': '#1d2e28', 'l': '#2b433a', 't': '#e6f4ee', 'm': '#8fb3a5',  # banner
}
RAMPS = [['d', 'o', 'y', 'h'], ['i', 'D', 'G', 'g', 's']]


def pb(*args):
    r = subprocess.run([*PIXELBOLT, *args], capture_output=True, text=True, encoding='utf-8')
    if r.returncode:
        raise SystemExit(f'pixelbolt {args[0]}: {r.stdout}{r.stderr}')
    return r.stdout


def save(name, recipe):
    p = os.path.join(HERE, name + '.json')
    with open(p, 'w', encoding='utf-8', newline='\n') as f:
        json.dump(recipe, f, indent=1)
        f.write('\n')
    pb('validate', p)
    return p


# ---- the mascot: a bolt that lives in a pocket ------------------------------

BOLT = [[16, 2], [25, 2], [20, 10], [27, 10], [13, 33], [16, 18], [7, 18]]  # both notches: right at 10, left at 18


def bolt_ops(eyes='open', mouth='smile', look=0):
    ops = [
        {'op': 'polygon', 'points': BOLT, 'color': 'y'},
        # light from the upper left, shade along the lower right
        {'op': 'line', 'x': 16, 'y': 3, 'x2': 9, 'y2': 15, 'color': 'h'},
        {'op': 'line', 'x': 17, 'y': 3, 'x2': 13, 'y2': 10, 'color': 'h'},
        {'op': 'line', 'x': 24, 'y': 2, 'x2': 20, 'y2': 9, 'color': 'o'},
        {'op': 'line', 'x': 23, 'y': 3, 'x2': 20, 'y2': 9, 'color': 'o'},
        {'op': 'line', 'x': 26, 'y': 11, 'x2': 15, 'y2': 30, 'color': 'o'},
        {'op': 'line', 'x': 25, 'y': 11, 'x2': 18, 'y2': 24, 'color': 'o'},
        {'op': 'line', 'x': 9, 'y': 18, 'x2': 16, 'y2': 18, 'color': 'o'},
    ]
    lx, rx = 13 + look, 20 + look
    if eyes == 'open':
        for x in (lx, rx):
            ops += [{'op': 'rect', 'x': x, 'y': 10, 'w': 2, 'h': 3, 'color': 'e'}, {'op': 'pixel', 'x': x, 'y': 10, 'color': 'w'}]
    elif eyes == 'shut':
        for x in (lx, rx):
            ops.append({'op': 'rect', 'x': x, 'y': 12, 'w': 2, 'h': 1, 'color': 'e'})
    elif eyes == 'glad':  # ^ ^
        for x in (lx, rx):
            ops += [{'op': 'pixel', 'x': x - 1, 'y': 12, 'color': 'e'}, {'op': 'pixel', 'x': x, 'y': 11, 'color': 'e'},
                    {'op': 'pixel', 'x': x + 1, 'y': 11, 'color': 'e'}, {'op': 'pixel', 'x': x + 2, 'y': 12, 'color': 'e'}]
    ops += [{'op': 'pixel', 'x': lx - 2, 'y': 13, 'color': 'r'}, {'op': 'pixel', 'x': rx + 2, 'y': 13, 'color': 'r'}]
    mx = 17 + look
    if mouth == 'smile':
        ops += [{'op': 'pixel', 'x': mx - 1, 'y': 14, 'color': 'e'}, {'op': 'rect', 'x': mx, 'y': 15, 'w': 2, 'h': 1, 'color': 'e'},
                {'op': 'pixel', 'x': mx + 2, 'y': 14, 'color': 'e'}]
    elif mouth == 'open':
        ops += [{'op': 'rect', 'x': mx - 1, 'y': 14, 'w': 4, 'h': 1, 'color': 'e'}, {'op': 'rect', 'x': mx, 'y': 15, 'w': 2, 'h': 1, 'color': 'r'}]
    ops.append({'op': 'outline', 'color': 'k', 'diagonal': False})
    return ops


W, H, TOP, RIM = 32, 42, 6, 23  # TOP: room above the bolt for its hops; RIM: where the pocket starts
PW = 24


def pocket_rows():
    """A jeans pocket: hem, stitches, sides that come to a blunt point."""
    straight = 8
    inset = [0] * straight + [0, 2, 5, 8]  # how far each side has moved in, per row
    rows = []
    for n in inset:
        row = ['.'] * PW
        for x in range(n, PW - n):
            row[x] = 'g'
        for x in range(PW - n - 3, PW - n):
            row[x] = 'G'
        row[PW - n - 2] = 'D'
        row[n] = row[PW - n - 1] = 'k'
        rows.append(row)
    for x in range(1, PW - 1):
        rows[0][x] = 's'
        rows[1][x] = 'g'
        rows[4][x] = 'G' if x < PW - 2 else 'D'
    rows[3][PW - 3] = rows[2][PW - 3] = 'G'
    for x in range(3, PW - 4):  # stitches: hem and sides
        if x % 3:
            rows[2][x] = 's'
    for y in (6, 7):
        rows[y][2] = rows[y][PW - 4] = 's'
    last = straight + 3
    for y in range(straight, last):  # the taper's edge
        n, m = inset[y], inset[y + 1]
        for x in list(range(n, m + 1)) + list(range(PW - m - 1, PW - n)):
            rows[y + 1 if x in (m, PW - m - 1) else y][x] = 'k'
    rows.append(['k' if 8 <= x < PW - 8 else '.' for x in range(PW)])
    for x in range(9, PW - 9):
        rows[last][x] = 'D'
    return [''.join(r) for r in rows]


POCKET = pocket_rows()


def mascot(dy=0, dx=0, sparks=(), alert=False, **face):
    layers = [
        {'name': 'inside', 'ops': [{'op': 'rect', 'x': 5, 'y': TOP + RIM - 2, 'w': 22, 'h': 4, 'color': 'i'}]},
        {'name': 'bolt', 'x': dx, 'y': TOP + dy, 'ops': bolt_ops(**face)},
        {'name': 'pocket', 'ops': [{'op': 'grid', 'x': 4, 'y': TOP + RIM, 'rows': POCKET}]},
    ]
    ops = []
    for x, y, big in sparks:
        if big:
            ops += [{'op': 'pixel', 'x': x + a, 'y': y + b, 'color': 'y'} for a, b in ((1, 0), (-1, 0), (0, 1), (0, -1))]
        ops.append({'op': 'pixel', 'x': x, 'y': y, 'color': 'z'})
    if alert:
        ops += [{'op': 'rect', 'x': 27, 'y': 3, 'w': 2, 'h': 5, 'color': 's'}, {'op': 'rect', 'x': 27, 'y': 10, 'w': 2, 'h': 2, 'color': 's'},
                {'op': 'outline', 'color': 'k'}]
    if ops:
        layers.append({'name': 'extras', 'ops': ops})
    return layers


def mascot_recipe():
    frames, idle, work, wait = [], [], [], []

    def add(group, name, ms, **kw):
        frames.append({'name': name, 'duration': ms, 'layers': mascot(**kw)})
        group.append(name)

    # idle: breathe, look about, blink
    add(idle, 'idle-0', 700, dy=1)
    add(idle, 'idle-1', 260, dy=0)
    add(idle, 'idle-2', 700, dy=0, look=-1)
    add(idle, 'idle-3', 120, dy=0, eyes='shut')
    add(idle, 'idle-4', 420, dy=0)
    add(idle, 'idle-5', 260, dy=1)
    add(idle, 'idle-6', 700, dy=1, look=1)
    add(idle, 'idle-7', 120, dy=1, eyes='shut')
    # work: hops, throwing sparks at the top
    hop = [(2, ()), (0, ()), (-3, ((4, 18, False),)), (-5, ((3, 14, True), (29, 17, False))),
           (-5, ((2, 10, False), (29, 13, True))), (-3, ((29, 9, False), (5, 7, False))), (0, ((6, 4, False),)), (2, ())]
    for n, (dy, sp) in enumerate(hop):
        up = 2 <= n <= 5
        add(work, f'work-{n}', 90, dy=dy, sparks=sp, eyes='glad' if up else 'open', mouth='open' if up else 'smile')
    # wait: pops up and asks for a tap
    for n, (dy, a, ms) in enumerate([(0, False, 160), (-2, True, 160), (-3, True, 420), (-2, True, 160), (0, True, 420), (0, False, 300)]):
        add(wait, f'wait-{n}', ms, dy=dy, alert=a, look=1, mouth='open' if a else 'smile')
    return {
        'version': 1, 'name': 'mascot', 'width': W, 'height': H, 'palette': PALETTE, 'ramps': RAMPS, 'frames': frames,
        'animations': {'idle': {'frames': idle}, 'work': {'frames': work}, 'wait': {'frames': wait}},
        'sheet': {'columns': 8},
    }


# ---- the README banner: a command appears, Run is tapped, it runs -----------

BW, BH = 176, 74


def banner_recipe():
    frames = []
    out = ['3.4G  CAMERA', '812M  SCREENSHOTS', '96M   EDITED']

    def add(ms, dy, sparks=(), typed=99, button=None, lines=0, done=False, finger=None, **face):
        ops = [{'op': 'rect', 'x': 0, 'y': 0, 'w': BW, 'h': BH, 'color': 'b'}]
        for x, y in ((6, 8), (47, 5), (30, 66), (8, 67), (170, 5), (172, 40), (4, 44), (44, 60)):
            ops.append({'op': 'pixel', 'x': x, 'y': y, 'color': 'l'})
        ops += [{'op': 'text', 'x': 53, 'y': 7, 'text': 'POCKETBOLT', 'color': 'D', 'scale': 2},
                {'op': 'text', 'x': 52, 'y': 6, 'text': 'POCKETBOLT', 'color': 'y', 'scale': 2}]
        # the card
        ops += [{'op': 'rect', 'x': 52, 'y': 23, 'w': 116, 'h': 44, 'color': 'l'}, {'op': 'rect', 'x': 53, 'y': 24, 'w': 114, 'h': 42, 'color': 'c'}]
        cmd = 'DU -SH DCIM/*'[:typed]
        ops.append({'op': 'text', 'x': 57, 'y': 28, 'text': '> ' + cmd, 'color': 't'})
        for n in range(lines):
            ops.append({'op': 'text', 'x': 57, 'y': 38 + n * 9, 'text': out[n], 'color': 'm'})
        if button:
            down = button == 'down'
            y = 42 + (1 if down else 0)
            ops += [{'op': 'rect', 'x': 57, 'y': 42, 'w': 27, 'h': 12, 'color': 'D'},
                    {'op': 'rect', 'x': 57, 'y': y, 'w': 27, 'h': 11, 'color': 'G' if down else 'g'},
                    {'op': 'text', 'x': 63, 'y': y + 3, 'text': 'RUN', 'color': 'b'}]
        if done:
            ops.append({'op': 'text', 'x': 141, 'y': 56, 'text': 'DONE', 'color': 'g'})
        if finger:
            x, y = finger
            ops.append({'op': 'grid', 'x': x, 'y': y, 'rows': ['..kk....', '.kttk...', '.kttk...', '.kttkkk.', '.kttttmk', 'kkttttmk', 'ktttttmk', 'kttttmmk', '.kttmmk.', '..kkkk..']})
        layers = [{'name': 'scene', 'ops': ops}]
        for l in mascot(dy=dy, sparks=sparks, **face):
            layers.append({**l, 'x': l.get('x', 0) + 10, 'y': l.get('y', 0) + 18})
        frames.append({'name': f'f{len(frames):02d}', 'duration': ms, 'layers': layers})

    add(500, 1, typed=0)
    for n in (3, 6, 9, 13):
        add(120, 0, typed=n, look=1)
    add(500, 0, button='up', look=1)
    add(120, 0, button='up', look=1, finger=(84, 54))
    add(120, 0, button='up', look=1, finger=(76, 50))
    add(260, 1, button='down', look=1, finger=(72, 48))
    add(110, -3, sparks=((4, 18, False),), eyes='glad', mouth='open', lines=0, finger=(78, 52))
    add(110, -5, sparks=((3, 14, True), (29, 17, False)), eyes='glad', mouth='open', lines=1)
    add(110, -5, sparks=((2, 10, False), (29, 13, True)), eyes='glad', mouth='open', lines=2)
    add(110, -3, sparks=((29, 9, False), (5, 7, False)), eyes='glad', mouth='open', lines=3)
    add(200, 0, lines=3, eyes='glad', done=True)
    add(1600, 0, lines=3, done=True, look=1)
    add(120, 0, lines=3, done=True, eyes='shut')
    add(1200, 0, lines=3, done=True)
    return {'version': 1, 'name': 'banner', 'width': BW, 'height': BH, 'palette': PALETTE, 'ramps': RAMPS, 'frames': frames,
            'animations': {'run': {'frames': [f['name'] for f in frames]}}}


# ---- Android: pixels to vector paths ----------------------------------------

def runs(im, keep):
    """Path data for every pixel keep() wants, one rectangle per horizontal run."""
    out = []
    px = im.load()
    for y in range(im.height):
        x = 0
        while x < im.width:
            x0 = x
            while x < im.width and keep(px[x, y]):
                x += 1
            if x > x0:
                out.append(f'M{x0},{y}h{x - x0}v1h{x0 - x}z')
            x = max(x, x0 + 1)
    return ''.join(out)


def vector(path, size, dp, paths):
    body = ''.join(f'    <path\n        android:fillColor="{c}"\n        android:pathData="{d}" />\n' for c, d in paths if d)
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write(f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Drawn by art/build.py -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{dp}dp"
    android:height="{dp}dp"
    android:viewportWidth="{size}"
    android:viewportHeight="{size}">
{body}</vector>
''')


def rgb(k):
    v = PALETTE[k]
    return tuple(int(v[i:i + 2], 16) for i in (1, 3, 5))


ICON = 62


def icons(frame):
    fig = frame.crop(frame.getbbox())
    size = ICON  # the 108 dp adaptive icon; the figure fills most of its 66 dp safe zone
    im = Image.new('RGBA', (size, size))
    im.paste(fig, ((size - fig.width) // 2, (size - fig.height) // 2))
    colours = {}
    for x in range(size):
        for y in range(size):
            p = im.getpixel((x, y))
            if p[3]:
                colours.setdefault(p[:3], 0)
                colours[p[:3]] += 1
    vector(os.path.join(RES, 'drawable', 'ic_foreground.xml'), size, 108,
           [('#%02X%02X%02X' % c, runs(im, lambda p, c=c: p[3] and p[:3] == c)) for c in sorted(colours, key=lambda c: -colours[c])])
    dark = {rgb('k'), rgb('e'), rgb('i')}
    vector(os.path.join(RES, 'drawable', 'ic_monochrome.xml'), size, 108,
           [('#FFFFFF', runs(im, lambda p: p[3] and p[:3] not in dark and p[:3] != rgb('s')))])
    return im


STAT = ['.......###..', '......####..', '......###...', '.....####...', '.....###....', '....########', '....#######.', '...#######..',
        '.....####...', '.....###....', '....###.....', '....##......']


def status_icon():
    im = Image.new('L', (12, 12))
    for y, r in enumerate(STAT):
        for x, c in enumerate(r):
            im.putpixel((x, y), 255 if c == '#' else 0)
    vector(os.path.join(RES, 'drawable', 'ic_stat.xml'), 12, 24, [('#FFFFFF', runs(im, lambda p: p > 0))])


if __name__ == '__main__':
    out = os.path.join(tempfile.gettempdir(), 'pocketbolt-art')
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out)
    m, b = save('mascot', mascot_recipe()), save('banner', banner_recipe())
    pb('inspect', m, '--out', os.path.join(out, 'mascot.png'))
    pb('inspect', b, '--out', os.path.join(out, 'banner.png'))
    pb('render', m, '--out', os.path.join(out, 'mascot'))
    sheet = [os.path.join(d, f) for d, _, fs in os.walk(os.path.join(out, 'mascot')) for f in fs if f == 'mascot.png' or f == 'sheet.png']
    nodpi = os.path.join(RES, 'drawable-nodpi')
    os.makedirs(nodpi, exist_ok=True)
    os.makedirs(MEDIA, exist_ok=True)
    print(sheet, sorted(os.listdir(os.path.join(out, 'mascot'))))
    im = Image.open(sheet[0]).convert('RGBA')
    im.save(os.path.join(nodpi, 'mascot.png'), optimize=True)
    icon = icons(im.crop((W, 0, 2 * W, H)))
    status_icon()
    for gif, name, extra in ((b, 'banner.gif', ['--scale', '5']), (m, 'mascot.gif', ['--animation', 'idle', '--scale', '6'])):
        t = os.path.join(out, name)
        pb('gif', gif, '--out', t, *extra)
        shutil.copy(t, os.path.join(MEDIA, name))
    big = Image.new('RGBA', (ICON, ICON), '#173C31')
    big.alpha_composite(icon)
    big.resize((ICON * 8, ICON * 8), Image.NEAREST).save(os.path.join(MEDIA, 'icon.png'), optimize=True)
    print(out)
