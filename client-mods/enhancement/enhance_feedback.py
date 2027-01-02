"""Original altar-aligned light effects."""
from io import BytesIO
from math import cos, pi, sin
from random import Random

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

from generate_xml import EFFECT_ORIGIN, EFFECT_SIZE, GEAR_CENTER, STONE_CENTER

SIZE = EFFECT_SIZE

def local_point(point):
    return tuple(axis - origin for axis, origin in zip(point, EFFECT_ORIGIN))

CENTER = local_point(GEAR_CENTER)
STONE = local_point(STONE_CENTER)
CHARGE_FRAMES = 32
RESULT_FRAMES = 16
GOLD = (255, 171, 53)
ICE = (89, 205, 255)
OUTCOME = {'ok': GOLD, 'fail': (255, 91, 64), 'ward': (95, 231, 255)}


def unit(t):
    return min(1.0, max(0.0, t))


def ease(t):
    t = unit(t)
    return t * t * (3 - 2 * t)


def polar(angle, radius):
    return CENTER[0] + cos(angle) * radius, CENTER[1] + sin(angle) * radius


def cubic(points, t):
    weights = ((1-t)**3, 3*t*(1-t)**2, 3*t*t*(1-t), t**3)
    return tuple(sum(p[axis]*w for p, w in zip(points, weights)) for axis in (0, 1))


def curve(t):
    # The painted brass pipe bends right at the stone and curves above its lip.
    bend = local_point((475, 381))
    if t < .56:
        points = (STONE, local_point((418, 411)), local_point((415, 352)), bend)
        return cubic(points, t / .56)
    points = (bend, local_point((512, 398)), local_point((515, 372)), CENTER)
    return cubic(points, (t - .56) / .44)


class Light:
    def __init__(self):
        self.layers = {}

    def mask(self, color):
        if color not in self.layers:
            image = Image.new('L', (SIZE, SIZE))
            self.layers[color] = image, ImageDraw.Draw(image)
        return self.layers[color][1]

    def line(self, points, color, strength, width=2):
        self.mask(color).line(points, fill=round(255 * unit(strength)), width=width, joint='curve')

    def dot(self, point, color, strength, radius):
        x, y = point
        self.mask(color).ellipse((x-radius, y-radius, x+radius, y+radius), fill=round(255 * unit(strength)))

    def star(self, point, color, strength, size):
        x, y = point
        self.mask(color).polygon(
            [(x-size, y), (x-1, y-1), (x, y-size*1.6), (x+1, y-1),
             (x+size, y), (x+1, y+1), (x, y+size*1.6), (x-1, y+1)],
            fill=round(255 * unit(strength)),
        )

    def frame(self):
        value = np.zeros((SIZE, SIZE, 3), dtype=np.float32)
        for color, (marks, _) in self.layers.items():
            crisp = np.asarray(marks, dtype=np.float32) / 255
            near = np.asarray(marks.filter(ImageFilter.GaussianBlur(2.4)), dtype=np.float32) / 255
            halo = np.asarray(marks.filter(ImageFilter.GaussianBlur(8)), dtype=np.float32) / 255
            value += (crisp + 1.6 * near + 1.4 * halo)[..., None] * np.asarray(color) / 255
        value = np.clip(value, 0, 1)
        alpha = value.max(axis=2)
        rgb = value / np.maximum(alpha[..., None], 1/255)
        rgba = Image.fromarray(np.round(np.dstack((rgb, alpha)) * 255).astype(np.uint8))
        out = BytesIO()
        rgba.resize((512, 512), Image.Resampling.BICUBIC).save(out, 'DDS', pixel_format='DXT5')
        return out.getvalue()


def charge_frame(index):
    effect = Light()
    t = index / (CHARGE_FRAMES - 1)
    reach = ease(t / .49)
    elapsed = ease((t - .27) / .64)
    gather = ease((t - .77) / .23)
    white = (255, 247, 215)

    # A bright ignition at the left socket and a moving head along the channel.
    for i in range(3):
        angle = pi * (i * 2/3 - 2*t)
        r = 23 + 4*i + 3*sin(t * 16)
        pts = [(STONE[0]+r*cos(angle+j*.095), STONE[1]+r*sin(angle+j*.095)) for j in range(17)]
        effect.line(pts, GOLD, .7 - .19*t, 3)
    effect.star(STONE, GOLD, .88 - .42*reach, 16 - 6*reach)
    points = [curve(reach*j/30) for j in range(31)]
    effect.line(points, GOLD, .35 + .35*(1-gather), 5)
    if reach > 0:
        tail = points[-8:]
        effect.line(tail, white, .9-.3*gather, 2)
        effect.star(points[-1], white, (1-gather)*.95, 12)

    # The pulse splits along both sides of the brass ring, lighting rune ticks.
    for direction, color in [(1, GOLD), (-1, ICE)]:
        sweep = elapsed * pi * 1.07
        angle = 2.27
        if sweep > 0:
            radius = 145 + 4*direction
            pts = [polar(angle+direction*sweep*j/70, radius) for j in range(71)]
            effect.line(pts, color, .86-.42*gather, 4)
            effect.line(pts[-11:], white, .94-.48*gather, 2)
            effect.star(pts[-1], color, 1-.7*gather, 15)
            for i in range(9):
                a = angle + direction*(i+.35)*pi/9
                if sweep > (i+.35)*pi/9:
                    effect.line([polar(a, radius-8), polar(a, radius+7)], color, .78-.39*gather, 2)

    # Deterministic motes stay coherent between frames and tighten toward the anvil.
    for i in range(60):
        rand = Random(400+i)
        orbit = (t + rand.random()) % 1
        angle = rand.uniform(0, 2*pi) + orbit * (1 if i%2 else -1)
        r = rand.uniform(128, 169) * (1-.66*gather) + orbit * 7
        strength = sin(pi*orbit) * (.25 + .75*min(1, reach*2))
        if i % 9 == 0:
            effect.star(polar(angle, r), white, strength, rand.uniform(2, 6))
        else:
            effect.dot(polar(angle, r), GOLD if i%3 else ICE, strength, rand.uniform(1, 2.25))
    for i in range(8):
        angle = i*pi/4 + t*.55
        if t > .62:
            r = 139 - 88*gather
            effect.line([polar(angle, r+16), polar(angle, max(34,r-25))], GOLD, gather, 3)
            effect.star(polar(angle,r), white, gather, 7)
    return effect.frame()


def result_frame(kind, index):
    effect = Light()
    t = index / RESULT_FRAMES
    color = OUTCOME[kind]
    white = (255, 249, 218) if kind != 'ward' else (224, 253, 255)
    front = ease(t/.62)
    opacity = (1 - t)**1.15
    radius = 44 + 115*front
    for side in range(8 if kind != 'ward' else 6):
        segments = 8 if kind != 'ward' else 6
        angle = side*2*pi/segments
        if kind == 'ward':
            effect.line([polar(angle, radius), polar(angle+2*pi/segments, radius)], color, opacity, 4)
        else:
            gap = .09 if kind == 'fail' else .035
            arc = [polar(angle+gap+j*(2*pi/segments-gap*2)/14, radius) for j in range(15)]
            effect.line(arc, color, opacity, 4)
        effect.star(polar(angle, radius), white, opacity, 9-5*t)

    for i in range(100):
        rand = Random(960+i)
        angle = rand.uniform(0, 2*pi)
        direction = 1 if i%2 == 0 else -1
        angle += direction * t * rand.uniform(.1,.47)
        r = rand.uniform(31,68) + front * rand.uniform(14,106)
        strength = opacity * rand.uniform(.43,1)
        point = polar(angle,r)
        if i%5 != 0:
            effect.line([polar(angle,max(30,r-13*strength)), point], color, strength, rand.choice((1,2,3)))
            effect.dot(point, white, strength, rand.uniform(1.2,2.1))
        else:
            effect.star(point, white, strength, rand.uniform(2,9))
    if t < .33:
        flash = (1-t/.33)**1.1
        for i in range(12):
            angle = i*pi/6
            effect.line([polar(angle,32),polar(angle,86+60*front)], color, flash, 5)
            effect.line([polar(angle,34),polar(angle,70+38*front)], white, flash, 2)
    return effect.frame()


def build_feedback():
    texture_root = 'Textures/UI/AetherfallEnhance'
    assets = {f'{texture_root}/charge_{i:02}.dds': charge_frame(i) for i in range(CHARGE_FRAMES)}
    for kind in OUTCOME:
        assets.update({f'{texture_root}/reveal_{kind}_{i:02}.dds': result_frame(kind,i)
                       for i in range(RESULT_FRAMES)})
    return assets
