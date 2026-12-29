#!/usr/bin/env python3
"""OWO's WhatsApp stickers (512x512 WebP, under 100 KB each) + the 96x96 tray picture. Drawn like Owo.kt draws him.
Run: python3 tools/make_stickers.py   -> app/src/main/assets/stickers/"""
import cairo, io, math, os, sys
from PIL import Image, ImageDraw, ImageFont, ImageFilter
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = sys.argv[1] if len(sys.argv) > 1 else ROOT + "/app/src/main/assets/stickers"
FONT = ROOT + "/app/src/main/assets/fonts/caveat.ttf"
CREAM, INK, RED, GOLD, BLUE, VINYL, HP = "FFFBF3", "1A1A1A", "FF4A2B", "F2B33D", "5AB8E8", "161616", "2B2B2B"
TAU = 2 * math.pi
def rgb(h, a=1): return (int(h[:2], 16) / 255, int(h[2:4], 16) / 255, int(h[4:], 16) / 255, a)

class Pen:
    def __init__(s, r=128, cx=256, cy=215):
        s.sf = cairo.ImageSurface(cairo.FORMAT_ARGB32, 512, 512); s.c = cairo.Context(s.sf); s.r, s.cx, s.cy, s.u = r, cx, cy, r / 13
        s.c.set_line_cap(cairo.LINE_CAP_ROUND); s.c.set_line_join(cairo.LINE_JOIN_ROUND)
    def fill(s, h, a=1): s.c.set_source_rgba(*rgb(h, a)); s.c.fill()
    def line(s, h, w, a=1): s.c.set_source_rgba(*rgb(h, a)); s.c.set_line_width(w); s.c.stroke()
    def oval(s, x, y, rx, ry):
        c = s.c; c.save(); c.translate(x, y); c.scale(rx, ry); c.new_sub_path(); c.arc(0, 0, 1, 0, TAU); c.restore()
    def arc(s, x, y, rx, ry, a0, a1):
        c = s.c; c.save(); c.translate(x, y); c.scale(rx, ry); c.new_sub_path(); c.arc(0, 0, 1, math.radians(a0), math.radians(a1)); c.restore()
    def rrect(s, x, y, w, h, q):
        c = s.c; c.new_sub_path()
        for ax, ay, a in ((x + w - q, y + q, -90), (x + w - q, y + h - q, 0), (x + q, y + h - q, 90), (x + q, y + q, 180)): c.arc(ax, ay, q, math.radians(a), math.radians(a + 90))
        c.close_path()

def owo(p, eyes="o", mouth="w", tilt=0, look=0, arms=(None, None), feet=True, blush=.4, body=True):
    """eyes: o ^ - u heart star big x; mouth: w W o D ~ ; arms = angle of the left and right arm in degrees (0 = straight out, 90 = up)"""
    c, r, cx, cy, u = p.c, p.r, p.cx, p.cy, p.u
    ground = cy + r + 4 * u
    if feet:
        for k in (-1, 1): p.oval(cx + k * r * .45, ground - 3.2 * u, 4 * u, 2.6 * u); p.fill(VINYL)
    c.save(); c.translate(cx, ground); c.rotate(math.radians(tilt)); c.translate(-cx, -ground)
    def arm(k, a):
        a = math.radians(a); sx, sy = cx + k * r * .92, cy + r * .38; ex, ey = sx + k * math.cos(a) * r * .85, sy - math.sin(a) * r * .85
        for w, h in ((5.4, "C9C2B5"), (3.4, CREAM)): c.move_to(sx, sy); c.line_to(ex, ey); p.line(h, w * u)
        p.oval(ex, ey, 3.8 * u, 3.8 * u); p.fill("C9C2B5"); p.oval(ex, ey, 2.9 * u, 2.9 * u); p.fill(CREAM)
        c.move_to(sx, sy); c.line_to(ex, ey); p.line(CREAM, 3.4 * u)
    for k, a in zip((-1, 1), arms):
        if a is not None: arm(k, a)
    p.oval(cx, cy, r * 1.08, r); p.fill(CREAM); p.oval(cx, cy, r * 1.08, r); p.line("000000", 1.2 * u, .2)
    p.arc(cx, cy - r * .16, r * 1.12, r * 1.06, 200, 340); p.line(HP, 2.4 * u)
    for k in (-1, 1): p.rrect(cx + k * r * 1.02 - 3.6 * u, cy - r * .38, 7.2 * u, r * .66, 3 * u); p.fill(RED)
    fx = cx + look * r * .22; ey = cy - r * .12; er = r * .24
    for k in (-1, 1):
        x = fx + k * r * .36
        if eyes == "o": p.oval(x, ey, er, er); p.line(INK, 1.8 * u); p.oval(x + look * er * .35, ey + er * .1, er * .42, er * .42); p.fill(INK)
        elif eyes == "big": p.oval(x, ey, er * 1.2, er * 1.2); p.line(INK, 1.8 * u); p.oval(x, ey, er * .26, er * .26); p.fill(INK)
        elif eyes == "wet":
            p.oval(x, ey, er * 1.15, er * 1.15); p.fill(INK); p.oval(x - er * .35, ey - er * .4, er * .4, er * .4); p.fill("FFFFFF"); p.oval(x + er * .4, ey + er * .35, er * .2, er * .2); p.fill("FFFFFF")
        elif eyes == "^": p.arc(x, ey + er * .3, er, er * .9, 200, 340); p.line(INK, 1.8 * u)
        elif eyes == "u": p.arc(x, ey - er * .1, er, er * .8, 25, 155); p.line(INK, 1.8 * u)
        elif eyes == "-": c.move_to(x - er, ey + er * .2); c.line_to(x + er, ey + er * .2); p.line(INK, 1.8 * u)
        elif eyes == ">":
            c.move_to(x - k * er * -.9, ey - er * .7); c.line_to(x - k * er * .6, ey); c.line_to(x + k * er * .9, ey + er * .7); p.line(INK, 1.8 * u)
        elif eyes == "heart": heart(p, x, ey, er * 1.35)
        elif eyes in ("side", "mad"):                                             # half-closed and looking away / a hard stare
            p.oval(x, ey, er * 1.1, er * 1.1); p.fill("FFFFFF"); p.oval(x, ey, er * 1.1, er * 1.1); p.line(INK, 1.6 * u)
            dx = er * .5 if eyes == "side" else -k * er * .2; p.oval(x + dx, ey + er * .25, er * .45, er * .45); p.fill(INK)
            c.save(); p.oval(x, ey, er * 1.5, er * 1.5); c.clip(); lid = (-.15, -.15) if eyes == "side" else ((-.75, .15) if k < 0 else (.15, -.75))
            c.move_to(x - er * 1.5, ey - er * 2); c.line_to(x + er * 1.5, ey - er * 2); c.line_to(x + er * 1.5, ey + er * lid[1]); c.line_to(x - er * 1.5, ey + er * lid[0]); c.close_path(); p.fill(CREAM); c.restore()
            c.move_to(x - er * 1.15, ey + er * lid[0]); c.line_to(x + er * 1.15, ey + er * lid[1]); p.line(INK, 1.9 * u)
    for k in (-1, 1): p.oval(fx + k * r * .72, ey + r * .32, 3 * u, r * .1); p.fill(RED, blush)
    my = cy + r * .32
    if mouth in "wW":
        w, h = r * .26, r * (.26 if mouth == "W" else .16)
        c.move_to(fx - w, my); c.line_to(fx - w / 2, my + h); c.line_to(fx, my); c.line_to(fx + w / 2, my + h); c.line_to(fx + w, my); p.line(INK, 1.6 * u)
    elif mouth == "o": p.oval(fx, my + r * .12, r * .13, r * .15); p.fill(INK)
    elif mouth == "D":
        c.new_path(); c.arc(fx, my - r * .02, r * .3, 0, math.pi); c.close_path(); p.fill(INK); c.save(); c.arc(fx, my - r * .02, r * .3, 0, math.pi); c.close_path(); c.clip()
        p.oval(fx, my + r * .3, r * .2, r * .14); p.fill(RED); c.restore()
    elif mouth == "~": c.move_to(fx - r * .24, my + r * .14); c.curve_to(fx - r * .1, my - r * .02, fx - r * .02, my + r * .02, fx, my + r * .1); c.curve_to(fx + r * .04, my + r * .2, fx + r * .14, my + r * .18, fx + r * .24, my + r * .04); p.line(INK, 1.6 * u)
    c.restore()

def heart(p, x, y, s, h=RED):
    c = p.c; c.move_to(x, y + s * .9); c.curve_to(x - s * 1.5, y - s * .1, x - s * .8, y - s * 1.1, x, y - s * .35); c.curve_to(x + s * .8, y - s * 1.1, x + s * 1.5, y - s * .1, x, y + s * .9); p.fill(h)
def note(p, x, y, s, h):
    c = p.c; p.oval(x, y, s * .34, s * .26); p.fill(h); c.move_to(x + s * .3, y); c.line_to(x + s * .3, y - s); c.curve_to(x + s * .5, y - s * .7, x + s * .75, y - s * .75, x + s * .7, y - s * .35); p.line(h, s * .13)
def drop(p, x, y, s): c = p.c; c.move_to(x, y - s); c.curve_to(x + s * .3, y - s * .3, x + s * .65, y, x + s * .6, y + s * .35); c.arc(x, y + s * .35, s * .6, 0, math.pi); c.curve_to(x - s * .65, y, x - s * .3, y - s * .3, x, y - s); p.fill(BLUE)
def spark(p, x, y, s, h):
    c = p.c; c.move_to(x, y - s)
    for i in range(1, 8): q = s if i % 2 == 0 else s * .3; a = math.pi * i / 4; c.line_to(x + math.sin(a) * q, y - math.cos(a) * q)
    c.close_path(); p.fill(h)

def bundle(p):
    owo(p, "wet", "~", blush=.5)
    for k in (-1, 1): drop(p, p.cx + k * p.r * .5, p.cy + p.r * .33, 17); drop(p, p.cx + k * p.r * .62, p.cy + p.r * .72, 13)
def sendit(p): owo(p, "big", "w", look=0, arms=(25, 25), blush=.5); spark(p, 70, 90, 24, GOLD); spark(p, 440, 90, 24, GOLD)
def saved(p):
    owo(p, "^", "W", arms=(65, 65))
    for x, y, s, h in ((62, 60, 26, GOLD), (452, 66, 30, RED), (110, 24, 16, BLUE), (406, 26, 16, GOLD)): spark(p, x, y, s, h)
def bruh(p):
    owo(p, "-", "w", tilt=-6); c, r = p.c, p.r
    for h, w in (("C9C2B5", 5.4), (CREAM, 3.4)): c.move_to(p.cx - r * .98, p.cy + r * .42); c.curve_to(p.cx - r * 1.5, p.cy + r * .3, p.cx - r * 1.2, p.cy - r * .3, p.cx - r * .7, p.cy - r * .24); p.line(h, w * p.u)
    x, y, w, h = p.cx - r * .78, p.cy - r * .56, r * .92, r * .66
    p.rrect(x, y, w, h, 16); p.fill(CREAM); p.rrect(x, y, w, h, 16); p.line("000000", 5, .3)
    for i in (1, 2, 3): c.move_to(x + w * i / 4, y + 8); c.line_to(x + w * i / 4, y + h * .45); p.line("000000", 5, .3)
def sleep(p):
    owo(p, "-", "o", tilt=5)
def jam(p):
    owo(p, "u", "w", tilt=-8, arms=(60, 5))
    for x, y, s, h in ((58, 92, 52, RED), (446, 118, 56, BLUE), (412, 52, 38, GOLD)): note(p, x, y, s, h)
def love(p):
    owo(p, "heart", "W", blush=.6)
    for x, y, s in ((62, 92, 26), (450, 70, 32), (404, 26, 16)): heart(p, x, y, s)
def what(p):
    owo(p, "big", "o", arms=(50, 50))
def dead(p):
    owo(p, "^", "D", tilt=9)
    drop(p, p.cx - p.r * .78, p.cy + p.r * .02, 20); drop(p, p.cx + p.r * 1.02, p.cy - p.r * .02, 20)
def hey(p): owo(p, "o", "w", look=.4, arms=(None, 38), blush=.5)
def show(p):
    owo(p, "^", "w", arms=(-48, -48), blush=.5); c = p.c; r = p.r           # the clapper board
    x, y, w, h = p.cx - r * .7, p.cy + r * .62, r * 1.4, r * .62
    p.rrect(x, y, w, h, 10); p.fill("2A2A2A"); c.save(); p.rrect(x, y, w, h * .3, 8); c.clip()
    for i in range(-1, 7): c.move_to(x + i * 34, y); c.line_to(x + i * 34 + 17, y); c.line_to(x + i * 34 - 3, y + h * .3); c.line_to(x + i * 34 - 20, y + h * .3); c.close_path(); p.fill("FFFFFF")
    c.restore(); c.move_to(p.cx - 13, y + h * .46); c.line_to(p.cx + 17, y + h * .66); c.line_to(p.cx - 13, y + h * .86); c.close_path(); p.fill(RED)

# ---- every day
def turned(p, deg, draw, dy=0):
    c = p.c; c.save(); c.translate(p.cx, p.cy + dy); c.rotate(math.radians(deg)); c.translate(-p.cx, -p.cy); draw(); c.restore()
def hand(p, x, y, k=1):
    p.oval(x, y, 3.8 * p.u * k, 3.8 * p.u * k); p.fill("C9C2B5"); p.oval(x, y, 2.9 * p.u * k, 2.9 * p.u * k); p.fill(CREAM)
def limb(p, pts, wide=1):
    c = p.c
    for h, w in (("C9C2B5", 5.4), (CREAM, 3.4)): c.move_to(*pts[0]); c.curve_to(*pts[1], *pts[2], *pts[3]); p.line(h, w * p.u * wide)
def rofl(p):                                                                       # on his back, kicking
    c = p.c; q = Pen.__new__(Pen); q.__dict__ = dict(p.__dict__); q.r = p.r * .86; q.u = q.r / 13; q.cx = p.cx + 6; q.cy = p.cy + 12; turned(q, -64, lambda: owo(q, ">", "D", arms=(-30, 28), blush=.6), 0)
    for x, y, q in ((70, 96, 20), (120, 52, 15), (54, 160, 13)): drop(p, x, y, q)
    for x0, y0, x1, y1 in ((448, 92, 478, 70), (462, 128, 498, 122), (424, 62, 436, 28)): c.move_to(x0, y0); c.line_to(x1, y1); p.line(GOLD, 9)
def weak(p):
    owo(p, ">", "D", tilt=-10, arms=(None, -20), blush=.6)
    for k in (-1, 1): drop(p, p.cx + k * p.r * .82 - 14, p.cy + p.r * .12, 24); drop(p, p.cx + k * p.r * 1.0 - 14, p.cy + p.r * .5, 16)
def sun(p, x, y, q):
    c = p.c
    for i in range(12): a = TAU * i / 12; c.move_to(x + math.cos(a) * q * 1.25, y + math.sin(a) * q * 1.25); c.line_to(x + math.cos(a) * q * 1.62, y + math.sin(a) * q * 1.62); p.line(GOLD, q * .2)
    p.oval(x, y, q, q); p.fill(GOLD)
def morning(p): sun(p, 440, 74, 34); owo(p, "^", "W", arms=(62, -38), blush=.5)
def night(p):
    c = p.c; owo(p, "u", "w", tilt=6, blush=.5); x, y = 92, 86
    p.oval(x, y, 48, 48); p.fill(GOLD); c.save(); c.set_operator(cairo.OPERATOR_CLEAR); p.oval(x + 24, y - 14, 42, 42); c.set_source_rgba(0, 0, 0, 1); c.fill(); c.restore()
    for q in ((428, 64, 20), (462, 118, 13), (150, 40, 12)): spark(p, *q, GOLD)
def okay(p):                                                                       # thumbs up
    owo(p, "^", "w", arms=(None, None), blush=.5); r = p.r; x, y = p.cx + r * 1.22, p.cy + r * .16; c = p.c
    limb(p, [(p.cx + r * .9, p.cy + r * .5), (p.cx + r * 1.1, p.cy + r * .62), (x, y + r * .5), (x, y + r * .15)])
    c.move_to(x - 2, y); c.line_to(x + 4, y - r * .36); p.line("C9C2B5", 5.2 * p.u * .8); p.oval(x, y + 6, r * .24, r * .2); p.fill("C9C2B5"); p.oval(x, y + 6, r * .19, r * .15); p.fill(CREAM); c.move_to(x - 2, y); c.line_to(x + 4, y - r * .36); p.line(CREAM, 3.2 * p.u * .8)
def coming(p):                                                                     # running, leaning into it
    c = p.c; r = p.r
    for y, w in ((130, 74), (186, 104), (242, 66)): c.move_to(26, y); c.line_to(26 + w, y); p.line(BLUE, 11)
    q = Pen.__new__(Pen); q.__dict__ = dict(p.__dict__); q.r = p.r * .9; q.u = q.r / 13; q.cy = p.cy + p.r * .1; q.cx = p.cx + 14; owo(q, "o", "D", tilt=13, look=.7, arms=(-25, 55), feet=False, blush=.5)
    for x, y, a in ((q.cx - r * .75, p.cy + r * 1.08, -35), (q.cx + r * .72, p.cy + r * 1.16, -20)): c.save(); c.translate(x, y); c.rotate(math.radians(a)); p.oval(0, 0, 4.4 * p.u, 2.7 * p.u); p.fill(VINYL); c.restore()
def clasp(p, eyes, mouth, tilt=0):
    owo(p, eyes, mouth, tilt=tilt, blush=.6); r = p.r; y = p.cy + r * .98
    for k in (-1, 1): limb(p, [(p.cx + k * r * .9, p.cy + r * .42), (p.cx + k * r * 1.02, p.cy + r * .9), (p.cx + k * r * .5, y + 6), (p.cx + k * r * .12, y)])
    hand(p, p.cx - r * .1, y, 1.15); hand(p, p.cx + r * .1, y, 1.15)
def thanks(p):
    clasp(p, "^", "w")
    for x, y, q in ((72, 96, 24), (446, 82, 30), (400, 34, 15)): heart(p, x, y, q)
def sorry(p): clasp(p, "wet", "~", tilt=-5); drop(p, p.cx + p.r * .62, p.cy + p.r * .3, 17)
def please(p):
    clasp(p, "wet", "o")
    for q in ((74, 80, 22), (440, 80, 22), (402, 34, 13)): spark(p, *q, GOLD)
def hungry(p):
    owo(p, "wet", "D", arms=(None, None), blush=.5); c = p.c; r = p.r; y = p.cy + r * .95                # an empty plate, fork and knife up
    for k in (-1, 1): limb(p, [(p.cx + k * r * .92, p.cy + r * .4), (p.cx + k * r * 1.2, p.cy + r * .5), (p.cx + k * r * 1.32, p.cy + r * .4), (p.cx + k * r * 1.3, p.cy + r * .2)])
    for k in (-1, 1): x = p.cx + k * r * 1.3; c.move_to(x, p.cy + r * .3); c.line_to(x, p.cy - r * .5); p.line("8A867F", 9)
    x = p.cx - r * 1.3
    for d in (-13, 0, 13): c.move_to(x + d, p.cy - r * .42); c.line_to(x + d, p.cy - r * .72); p.line("8A867F", 7)
    c.move_to(x - 13, p.cy - r * .42); c.line_to(x + 13, p.cy - r * .42); p.line("8A867F", 8)
    x = p.cx + r * 1.3; c.move_to(x - 4, p.cy - r * .74); c.curve_to(x + 22, p.cy - r * .6, x + 20, p.cy - r * .3, x + 4, p.cy - r * .22); c.line_to(x - 4, p.cy - r * .22); c.close_path(); p.fill("8A867F")
    for k in (-1, 1): hand(p, p.cx + k * r * 1.3, p.cy + r * .2)
    p.oval(p.cx, y, r * .72, r * .17); p.fill("B9B3A7"); p.oval(p.cx, y - 4, r * .7, r * .15); p.fill("FFFFFF"); p.oval(p.cx, y - 4, r * .46, r * .09); p.line("D5CFC4", 4)
def broke(p):                                                                      # a wallet with one moth in it
    owo(p, "wet", "~", arms=(-42, -42), blush=.5); c = p.c; r = p.r; x, y, w, h = p.cx - r * .62, p.cy + r * .74, r * 1.24, r * .52
    p.rrect(x, y, w, h, 14); p.fill("7A4A2B"); p.rrect(x + 8, y - 4, w - 16, h * .36, 8); p.fill("3A2416"); p.rrect(x, y + h * .24, w, h * .76, 14); p.fill("94603A")
    p.rrect(x + 9, y + h * .32, w - 18, h * .6, 10); c.set_dash([9, 8]); p.line("D9B48F", 3.5); c.set_dash([])
    mx, my = 428, 96; c.move_to(p.cx + r * .45, y); c.curve_to(p.cx + r * 1.5, y - 60, mx - 70, my + 70, mx - 12, my + 26); c.set_dash([3, 14]); p.line("8A867F", 6); c.set_dash([])
    for k in (-1, 1): p.oval(mx + k * 17, my - 5, 18, 14); p.fill("A8A093"); p.oval(mx + k * 12, my + 11, 11, 10); p.fill("BDB5A8")
    p.oval(mx, my, 5, 17); p.fill("4A443B")
def sure(p): owo(p, "side", "~", look=.25, blush=.25)
def excuse(p):
    owo(p, "mad", "~", arms=(-50, -50), blush=.75); c = p.c
    for k in (-1, 1):
        for d in (0, 30): x = p.cx + k * (p.r * 1.3 + d); c.move_to(x, 78 - d * .3); c.curve_to(x + k * 16, 62 - d * .3, x - k * 8, 46 - d * .3, x + k * 10, 26 - d * .3); p.line(RED, 10)
def hug(p):
    owo(p, "^", "W", arms=(18, 18), blush=.65)
    for x, y, q in ((60, 70, 24), (452, 70, 24)): heart(p, x, y, q)
def birthday(p):
    owo(p, "^", "D", arms=(-46, -46), blush=.5); c = p.c; r = p.r; x, y, w, h = p.cx - r * .66, p.cy + r * .84, r * 1.32, r * .5
    p.rrect(x, y, w, h, 14); p.fill("FFD3C6"); p.rrect(x, y, w, h * .42, 12); p.fill(RED)
    for i in range(5): p.oval(x + w * (i + .5) / 5, y + h * .42, w / 10, h * .15); p.fill(RED)
    for i, q in enumerate((BLUE, GOLD, BLUE)): a = p.cx + (i - 1) * r * .36; c.move_to(a, y); c.line_to(a, y - 20); p.line(q, 9); p.oval(a, y - 32, 5, 10); p.fill(GOLD)
    for a, b, q, k in ((60, 70, 20, BLUE), (454, 62, 24, GOLD), (112, 26, 14, RED), (408, 26, 15, RED)): spark(p, a, b, q, k)
def popcorn(p):
    owo(p, "big", "o", arms=(None, None), blush=.5); c = p.c; r = p.r; x, y, w, h = p.cx - r * .46, p.cy + r * .74, r * .92, r * .66
    for i, (a, b) in enumerate(((.12, .02), (.34, -.1), (.56, -.12), (.78, -.04), (.92, .04), (.24, .06), (.66, .04))): p.oval(x + w * a, y + h * b, 17, 15); p.fill("FFF3C9"); p.oval(x + w * a, y + h * b, 17, 15); p.line("E3C36A", 3.5)
    c.move_to(x, y + 6); c.line_to(x + w, y + 6); c.line_to(x + w * .86, y + h); c.line_to(x + w * .14, y + h); c.close_path(); c.save(); path = c.copy_path(); p.fill("FFFFFF"); c.append_path(path); c.clip()
    for i in range(0, 7, 2): c.move_to(x + w * i / 7, y); c.line_to(x + w * (i + 1) / 7, y); c.line_to(x + w * (.14 + .72 * (i + 1) / 7), y + h); c.line_to(x + w * (.14 + .72 * i / 7), y + h); c.close_path(); p.fill(RED)
    c.restore()
    limb(p, [(p.cx - r * .92, p.cy + r * .42), (p.cx - r * 1.05, p.cy + r * .8), (p.cx - r * .8, p.cy + r * 1.12), (p.cx - r * .42, p.cy + r * 1.06)]); hand(p, p.cx - r * .42, p.cy + r * 1.06)
    limb(p, [(p.cx + r * .92, p.cy + r * .42), (p.cx + r * 1.05, p.cy + r * .8), (p.cx + r * .8, p.cy + r * 1.12), (p.cx + r * .42, p.cy + r * 1.06)]); hand(p, p.cx + r * .42, p.cy + r * 1.06)
def nope(p):                                                                       # arms crossed in an X
    owo(p, "-", "~", blush=.3); r = p.r
    for k in (-1, 1): limb(p, [(p.cx + k * r * .92, p.cy + r * .5), (p.cx + k * r * .7, p.cy + r * 1.08), (p.cx + k * r * .1, p.cy + r * 1.0), (p.cx - k * r * .44, p.cy + r * .68)], 1.1); hand(p, p.cx - k * r * .44, p.cy + r * .68, 1.1)
def reply(p):                                                                      # staring at a quiet phone
    owo(p, "side", "o", look=.5, blush=.4); c = p.c; r = p.r; x, y = p.cx + r * 1.02, p.cy - r * .1
    limb(p, [(p.cx + r * .85, p.cy + r * .6), (p.cx + r * 1.1, p.cy + r * .85), (p.cx + r * 1.4, p.cy + r * .8), (p.cx + r * 1.4, p.cy + r * .5)])
    c.save(); c.translate(x + r * .4, y + r * .1); c.rotate(math.radians(8)); p.rrect(-r * .27, -r * .5, r * .54, r * 1.0, 13); p.fill(VINYL); p.rrect(-r * .22, -r * .41, r * .44, r * .8, 5); p.fill("DFF3E4")
    for i in range(3): p.oval(-r * .12 + i * r * .12, 0, 7, 7); p.fill("8A867F")
    c.restore(); hand(p, p.cx + r * 1.4, p.cy + r * .5)
# ---- the Luganda pack
def lookat(p):                                                                     # points at "this one" and tries not to laugh
    owo(p, "^", "D", tilt=-7, look=-.25, blush=.6); r = p.r; x, y = p.cx + r * 1.62, p.cy - r * .12
    limb(p, [(p.cx + r * .9, p.cy + r * .4), (p.cx + r * 1.15, p.cy + r * .5), (p.cx + r * 1.3, p.cy + r * .2), (x - 34, y + 10)]); c = p.c
    c.move_to(x - 30, y + 6); c.line_to(x + 10, y - 6); p.line("C9C2B5", 4.0 * p.u); hand(p, x - 32, y + 8, 1.1); c.move_to(x - 30, y + 6); c.line_to(x + 10, y - 6); p.line(CREAM, 2.4 * p.u)
    drop(p, p.cx - r * .95, p.cy - r * .3, 22)
def headgrab(p):                                                                   # both hands on his head
    owo(p, "big", "D", blush=.5); r = p.r
    for k in (-1, 1): limb(p, [(p.cx + k * r * .95, p.cy + r * .4), (p.cx + k * r * 1.6, p.cy + r * .2), (p.cx + k * r * 1.45, p.cy - r * .8), (p.cx + k * r * .62, p.cy - r * .82)]); hand(p, p.cx + k * r * .62, p.cy - r * .82, 1.1)
def yes(p):                                                                        # a hand behind the ear
    owo(p, "o", "o", tilt=8, look=.45, blush=.4); r = p.r; c = p.c
    limb(p, [(p.cx + r * .95, p.cy + r * .5), (p.cx + r * 1.5, p.cy + r * .5), (p.cx + r * 1.6, p.cy + r * .1), (p.cx + r * 1.36, p.cy - r * .1)]); hand(p, p.cx + r * 1.36, p.cy - r * .1, 1.15)
    for q in (26, 48): c.new_sub_path(); c.arc(448, 92, q, math.radians(130), math.radians(230)); p.line(BLUE, 9)
def pity(p): owo(p, "wet", "~", tilt=-8, arms=(None, 8), blush=.55); drop(p, p.cx - p.r * .55, p.cy + p.r * .32, 15)
def hearts(p):
    owo(p, "heart", "W", arms=(40, 40), blush=.65)
    for x, y, q in ((62, 74, 26), (452, 74, 30), (112, 28, 14), (404, 24, 15)): heart(p, x, y, q)

GREY = "8A867F"
DAILY = [("rofl", rofl, "HAHAHAHA!", RED), ("weak", weak, "I can't breathe", GOLD), ("morning", morning, "good morning", GOLD), ("night", night, "good night", BLUE), ("okay", okay, "okay!", RED), ("coming", coming, "on my way", BLUE),
         ("thanks", thanks, "thank you", RED), ("sorry", sorry, "I'm sorry", BLUE), ("please", please, "pleeease", GOLD), ("hungry", hungry, "so hungry", RED), ("broke", broke, "I'm broke", GREY), ("sure", sure, "hmm, sure", GREY),
         ("excuse", excuse, "excuse me?!", RED), ("hug", hug, "come here", RED), ("birthday", birthday, "happy birthday!", GOLD), ("popcorn", popcorn, "tell me everything", RED), ("nope", nope, "nope", GREY), ("reply", reply, "reply me!", BLUE)]
LUGANDA = [("lg_lookat", lookat, "Kale nolaba", RED), ("lg_banange", headgrab, "Banange!", GOLD), ("lg_hello", hey, "Oli otya?", RED), ("lg_thanks", thanks, "Webale nyo!", RED), ("lg_yes", yes, "Wangi?", BLUE), ("lg_coming", coming, "Nzija!", BLUE),
           ("lg_hungry", hungry, "Enjala ennuma", RED), ("lg_broke", broke, "Ssente ziweddewo", GREY), ("lg_sorry", sorry, "Nsonyiwa", BLUE), ("lg_bambi", pity, "Bambi...", GOLD), ("lg_love", hearts, "Nkwagala", RED),
           ("lg_morning", morning, "Wasuze otya?", GOLD), ("lg_night", night, "Sula bulungi", BLUE)]
ALL = [("hey", hey, "hey you!", RED), ("sendit", sendit, "send me that video", RED), ("bundle", bundle, "who finished\nmy bundle?", BLUE), ("saved", saved, "saved it!", RED),
       ("dead", dead, "I'm dead", GOLD), ("jam", jam, "this is my jam", BLUE), ("love", love, "need this", RED), ("bruh", bruh, "not again...", "8A867F"),
       ("what", what, "WHAT", RED), ("sleep", sleep, "5 more minutes", "8A867F"), ("show", show, "one more episode", GOLD)]

def text(img, s, color):
    size = 96
    while True:
        f = ImageFont.truetype(FONT, size); f.set_variation_by_axes([700]); d = ImageDraw.Draw(img); b = d.multiline_textbbox((0, 0), s, font=f, spacing=-14, align="center", stroke_width=0)
        if b[2] - b[0] <= 462 and b[3] - b[1] <= 126: break
        size -= 4
    x = 256 - (b[0] + b[2]) / 2; y = 424 - (b[1] + b[3]) / 2
    d.multiline_text((x, y), s, font=f, fill="#" + color, spacing=-14, align="center"); return img

def picture(draw, cap, color, r=122, cy=190):
    p = Pen(r, 256, cy); draw(p); p.sf.flush()
    b = bytes(p.sf.get_data()); im = Image.frombuffer("RGBa", (512, 512), b, "raw", "BGRa", 0, 1).convert("RGBA")
    if draw is sleep:
        d = ImageDraw.Draw(im)
        for x, y, s in ((424, 92, 56), (468, 40, 76)): f = ImageFont.truetype(FONT, s); f.set_variation_by_axes([700]); d.text((x, y), "z", font=f, fill="#5AB8E8", anchor="mm")
    if cap: im = text(im, cap, color)
    a = im.getchannel("A").point(lambda v: 255 if v > 40 else 0).filter(ImageFilter.MaxFilter(15)).filter(ImageFilter.GaussianBlur(1.6))   # the white edge every sticker has
    base = Image.new("RGBA", im.size, (255, 255, 255, 0)); base.putalpha(a); return Image.alpha_composite(base, im)

if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    from concurrent.futures import ThreadPoolExecutor
    def one(x):
        name, draw, cap, col = x; im = picture(draw, cap, col); q = 90
        while True:
            im.save(f"{OUT}/{name}.webp", "WEBP", quality=q, method=4)
            if os.path.getsize(f"{OUT}/{name}.webp") < 95_000: break
            q -= 8
    list(ThreadPoolExecutor(3).map(one, ALL + DAILY + LUGANDA))
    t = picture(lambda p: owo(p, "o", "w", blush=.5), "", RED, r=176, cy=250).resize((96, 96), Image.LANCZOS); t.save(f"{OUT}/tray.png", optimize=True)
    picture(lambda p: owo(p, "^", "D", tilt=-7, look=-.25, blush=.6), "", RED, r=176, cy=250).resize((96, 96), Image.LANCZOS).save(f"{OUT}/tray_luganda.png", optimize=True)
    print({f: os.path.getsize(f"{OUT}/{f}") for f in sorted(os.listdir(OUT))})
