"""Small integer-grid drawing primitives. Coordinates include the last pixel."""
import struct
import zlib
from functools import cache


@cache
def rgb(color):
    return bytes.fromhex(color + 'ff') if color else bytes(4)


def blend(a, b, t):
    t = min(1, max(0, t))
    return bytes(round(x * (1-t) + y * t) for x, y in zip(rgb(a)[:3], rgb(b)[:3])).hex()


class Image:
    def __init__(self, w=24, h=24, fill=None):
        self.w, self.h = w, h
        self.rows = [[fill] * w for _ in range(h)]

    def point(self, x, y, color):
        if 0 <= x < self.w and 0 <= y < self.h:
            self.rows[y][x] = color

    def box(self, x, y, x2, y2, color):
        lo, hi = max(0, x), min(self.w, x2+1)
        if hi > lo:
            for j in range(max(0, y), min(y2+1, self.h)):
                self.rows[j][lo:hi] = [color] * (hi-lo)

    def path(self, color, *points, width=1):
        a = width // 2
        b = width - a - 1
        for (x, y), (u, v) in zip(points, points[1:]):
            n = max(1, abs(u-x), abs(v-y))
            for i in range(n+1):
                j, k = round(x + (u-x)*i/n), round(y + (v-y)*i/n)
                self.box(j-a, k-a, j+b, k+b, color)

    def poly(self, color, *points):
        edges = [*points, points[0]]
        for y in range(min(p[1] for p in points), max(p[1] for p in points)+1):
            cuts = sorted(round(x + (y-v)*(u-x)/(w-v))
                          for (x,v), (u,w) in zip(edges, edges[1:])
                          if min(v,w) <= y < max(v,w))
            for a, b in zip(cuts[::2], cuts[1::2]):
                self.box(a, y, b, y, color)
        self.path(color, *edges)

    def bevel(self, x, y, u, v, radius, color):
        for row in range(y,v+1):
            d = max(0, radius - min(row-y, v-row))
            self.box(x+d, row, u-d, row, color)

    def stamp(self, source, x, y, scale):
        for j, row in enumerate(source.rows):
            for i, c in enumerate(row):
                if c:
                    u, v = x + i*scale, y + j*scale
                    self.box(u, v, u+scale-1, v+scale-1, c)

    def outline(self, color):
        copy = [r[:] for r in self.rows]
        for y, row in enumerate(copy):
            for x, c in enumerate(row):
                if not c:
                    for u,v in ((x+1,y),(x-1,y),(x,y-1),(x,y+1)):
                        if 0 <= u < self.w and 0 <= v < self.h and copy[v][u]:
                            self.point(x,y,color)
                            break

    def png(self):
        def chunk(tag, data):
            return (struct.pack('>I', len(data)) + tag + data +
                    struct.pack('>I', zlib.crc32(tag + data)))
        raw = b''.join(b'\0' + b''.join(map(rgb,row)) for row in self.rows)
        head = struct.pack('>IIBBBBB', self.w, self.h, 8, 6, 0, 0, 0)
        return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', head) +
                chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b''))
