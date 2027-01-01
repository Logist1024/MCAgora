"""Starneedle Hall at dusk, 480×160. All silhouettes are drawn here."""
from math import hypot, sin
from random import Random
from pixels import Image, blend


def panorama():
    im = Image(480,160)
    rng = Random(2709)
    rand, pick = rng.randint, rng.choice
    b, d, p, l = im.box, im.point, im.poly, im.path
    # Sunset reflected in the lake.
    sx, sy = 298, 71
    ramp = [(0,'25325a'),(30,'70638b'),(53,'de8286'),(75,'ffbe86'),
            (94,'ffdc91'),(105,'e8917e'),(106,'efae90'),(119,'9e7886'),(153,'365975')]
    for (y,a),(z,c) in zip(ramp,ramp[1:]):
        for j in range(y,z+1):
            shade = blend(a,c,(j-y)/(z-y))
            b(0,j,479,j,shade)
            for x in range(sx-106,sx+107):
                dist = hypot(x-sx,(j-sy)*1.3)
                d(x,j,blend(shade,'ffdc86',max(0,1-dist/105)**2 * .94))
    for _ in range(90):
        d(rand(0,479),rand(0,32),pick(['e7c9aa','9c90af','a099bd']))
    for x,y in [(123,8),(241,18),(321,9),(369,23),(440,12)]:
        b(x-1,y,x+1,y,'ffce99'); b(x,y-1,x,y+1,'fff5bf')
    for _ in range(25):
        x,y = rand(0,479),rand(8,60)
        tone = blend('5b537d','ef8677',(y-8)/54)
        light = blend('876087','ffce8b',(y-8)/54)
        for j in range(rand(3,10)):
            w,h = rand(4,28),rand(0,3)
            x += rand(-5,10)
            b(x,y-h,x+w,y,tone); b(x+1,y+1,x+w-3,y+1,light)
            y += rand(-3,1)
    for x in range(sx-13,sx+14):
        dy = round((13**2-(x-sx)**2)**.5)
        b(x,sy-dy,x,sy+dy,'fff8bb')
    for _ in range(30):
        x,y = rand(228,350),rand(59,82)
        b(x,y,x+rand(3,29),y,pick(['ffbd7c','ffd986']))
    for _ in range(330):
        x,y = rand(0,479),rand(106,159)
        b(x,y,x+rand(1,9),y,blend('ffbf96','645978',(y-106)/44))
    for _ in range(78):
        x,y = rand(278,317),rand(106,159)
        b(x,y,x+rand(1,12),y,pick(['ffc780','ffe895','f5a478']))

    # Three stepped ridges. Sun-facing facets follow the slope of each peak.
    def ridge(points, base, shadow, light, snow):
        for (x,y),(u,v) in zip(points,points[1:]):
            for i in range(x,u):
                top = round(y+(v-y)*(i-x)/(u-x)+1.4*sin(i*.4)+rand(-1,1))
                b(i,top,i,base,shadow)
                if (y < v) == (x < sx):
                    b(i,top,i,top+rand(0,2),light)
        for (a,_),(x,y),(z,_) in zip(points,points[1:],points[2:]):
            if y > 73:
                continue
            side = 1 if x<sx else -1
            def face(c,h,w):
                p(c,(x,y),(x+side*rand(1,4),y+4),(x+w*side,y+h),
                  (x+side*3,y+h-4),(x+side*6,y+h+1),(x-side*1,y+5))
            face(light,rand(10,20),rand(8,14))
            face(snow,rand(6,9),rand(3,7))

    ridge([(-4,52),(42,77),(91,34),(139,69),(165,43),(198,76),(228,52),
           (257,78),(273,68),(292,88),(326,74),(357,37),(384,78),(428,45),(484,70)],
          105,'976080','cd7582','ffb288')
    ridge([(-3,65),(66,33),(126,83),(149,58),(182,85),(206,62),(247,93),
           (255,86),(270,92),(277,88),(308,101),(354,66),(398,76),(448,38),(489,74)],
          106,'584c73','936182','e38a80')

    def fir(x,y,h,c,edge):
        b(x,y-h,x,y,c)
        for row in range(3,h-1):
            half = int(row*.2 * (.47 + .53*((row+h//6)%(h//4))/(h//4)))
            width = half+rand(0,1); j = y-h+row
            b(x-width,j,x+half,j,c)
            if rand(0,3):
                d(x-width if x>sx else x+half,j,edge)
    for x0,x1,y0,y1 in [(0,255,75,106),(189,281,92,108),(309,470,107,58),(443,480,57,76)]:
        for x in range(x0,x1):
            y = round(y0+(x-x0)/(x1-x0)*(y1-y0)+2*sin(x*.13))
            b(x,y,x,108,'3e4566')
            if rand(0,2)==0:
                fir(x,y+1,rand(5,12),'3e4566','845575')
    for x,y in [(275,48),(281,44),(316,51),(324,45),(331,47)]:
        l('533e5c',(x-2,y-1),(x,y),(x+2,y-1))

    # Homes and the viaduct along the low quay.
    def cottage(x,y,w,h,roof):
        b(x-w,y-h,x+w,y,'563b49'); b(x-w,y-h,x,y,'bd6753')
        p('242d4b',(x-w-2,y-h),(x-w//2,y-h-w),(x+w//2,y-h-w),(x+w+2,y-h))
        p(roof,(x-w-2,y-h),(x-w//2,y-h-w),(x+1,y-h-w),(x-w//2+1,y-h))
        l('e98b62',(x-w-2,y-h),(x-w//2,y-h-w))
        for i in range(x-w+1,x+w-1,4):
            b(i,y-h+2,i+1,y-h+4,'ec8b48'); d(i,y-h+2,'ffe093')
    for x in (216,223,235,244,253,322,331,337):
        cottage(x,108,rand(3,5),rand(5,7),'86485c')
    for x in range(236,354,16):
        p('292f4d',(x,112),(x+2,112),(x+2,107),(x+6,103),(x+11,103),(x+15,107),
          (x+15,112),(x+16,112),(x+16,101),(x,101))
        b(x,100,x+16,100,'ad6350'); b(x,97,x+1,101,'513248'); d(x,96,'ffda7f')
        b(x-1,112,x+4,112,'463959')
    for x in range(307,480):
        y = int(121-(x-307)*.46+2*sin(x*.11)+rand(0,1))
        base = int(121+(x-307)*.27+2*sin(x*.15))
        b(x,y,x,base,'182e44')
        b(x,y,x,y+rand(4,10),'253b47')
        d(x,base+rand(0,1),'251f39')
    for x in [341,349,360,378,407,419,427,436,443,455,470]:
        fir(x,103,rand(38,76),'193348','596061')
    for x in (339,352,419,444,460):
        cottage(x,106,rand(7,11),rand(12,17),'367076')

    # The hall: ochre timber frame, verdigris copper tiles, star and clock.
    tim, shade, sun, light = '372438','1a263e','ed9252','ffdc7d'
    def glow(x,y,r):
        for j in range(y-r,y+r+1):
            for i in range(x-r,x+r+1):
                if 0<=i<480 and 0<=j<160:
                    c = im.rows[j][i]
                    d(i,j,blend(c,'ff8226',max(0,1-hypot(i-x,j-y)/r)*.39))
    def window(x,y,w,h):
        b(x-1,y-1,x+w,y+h,tim); b(x,y,x+w-1,y+h-1,'e87d44')
        b(x,y,x+w-1,y+h//2,light); b(x+w//2,y,x+w//2,y+h-1,'7c3f33')
        b(x,y+h//3,x+w-1,y+h//3,'a8523b')
        glow(x+w//2,y+h//2,w)
    def roof(x,y,r,h,depth):
        for j in range(h+1):
            w = round(r*(j/h)**1.45)
            b(x-w-1,y+j,x+depth+w+1,y+j,shade)
            b(x-w,y+j,x+w//2,y+j,'337a7a')
            b(x+w//2,y+j,x+w+depth-1,y+j,'21485d')
            if j%4==0:
                b(x-w,y+j,x+w//2,y+j,'285766')
                b(x+w//2,y+j,x+w+depth-1,y+j,shade)
            d(x-w,y+j,'ffd272'); d(x-w+1,y+j,'87ba8c')
            for _ in range(w//3):
                d(x+rand(-w+1,w+depth),y+j,pick(['387376','335669']))
        b(x-r-2,y+h+1,x+r+depth+1,y+h+3,shade)
        b(x-r-1,y+h+1,x+r+2,y+h+1,'ac6844')
    # Square watchtower.
    b(388,47,409,109,shade); b(389,48,402,98,'be6c4a'); b(390,50,400,94,'f3b563')
    b(404,50,408,91,'673849')
    for y in [48,65,80]:
        b(387,y,410,y+2,tim); b(388,y,402,y,'914941')
    for x in [391,397,405]:
        window(x,70,3,7)
    im.bevel(389,51,401,63,4,tim); im.bevel(390,52,400,62,3,'cd773e')
    im.bevel(391,53,399,61,2,light); l(tim,(395,54),(395,57),(398,59)); glow(395,57,10)
    b(397,6,397,21,tim); b(397,6,397,7,light)
    p('236474',(398,8),(408,9),(416,7),(411,11),(416,14),(406,16),(398,14))
    l('6dcdb4',(398,8),(407,9),(416,7)); b(401,10,402,13,'ffca63')
    roof(397,17,13,28,3); b(396,15,398,18,'e69e50'); d(396,15,light)
    # Gable, rows of timber windows and illuminated crest.
    b(350,75,396,110,shade); b(352,74,383,102,'d78351'); b(384,73,395,102,'713c3f')
    for x in range(352,396,8):
        b(x,75,x+1,102,tim); window(x+2,82,5,8); window(x+2,94,5,7)
    b(350,91,396,93,tim); b(350,91,382,91,'985444')
    roof(367,38,22,38,13)
    p(tim,(345,80),(368,42),(390,80))
    p('ce8452',(349,79),(368,48),(386,79))
    l(shade,(346,79),(368,43),(390,79),width=3)
    l(light,(345,78),(367,42)); b(367,34,368,42,'fdcd72'); b(365,36,370,37,light)
    for x,y in [(354,73),(360,62),(368,49),(375,62),(381,74)]:
        b(x,y,x+1,79,tim)
    for r,c in [(11,tim),(9,'efac50'),(8,'1c4d5d'),(5,'44bca5')]:
        p(c,(368-r,66),(368,66-r),(368+r,66),(368,66+r))
    b(368,59,368,73,light); b(361,66,375,66,light); b(367,65,369,67,'76dfbe')
    b(349,78,387,80,tim); b(351,79,382,79,'995432'); b(349,102,396,106,tim)
    # Foreground promenade.
    for x in (330,345,389,420):
        b(x,94,x,112,tim); b(x-2,94,x+2,99,tim); b(x-1,95,x+1,98,light); glow(x,97,8)
    b(327,110,423,114,'22263d'); b(328,110,413,110,'905550')
    for x,y in [(322,115),(359,113),(404,111),(425,106),(448,96),(197,107)]:
        for _ in range(22):
            u,v = x+rand(-9,9),y-rand(0,13)
            im.bevel(u-3,v-3,u+2,v+3,1,pick(['653144','9e4240','de6940']))
            b(u-2,v-3,u,v-3,'ef9043')
    for side in [-1,1]:
        for x in range(0,480):
            t = x-280 if side < 0 else 365-x
            if t > 0:
                continue
            y = int(150+t*.31+sin(x*.07)*5)
            b(x,y,x,159,'14273b')
            if rand(0,4)==0:
                fir(x,y+8,rand(12,35),'14273b','294458')
        for x in range(0,480,4):
            t = x-217 if side < 0 else 413-x
            if t > 0:
                continue
            y = int(161+t*.18+4*sin(x*.06))
            b(x,y,x+3,159,'0c1c2b')
            fir(x,y+8,rand(15,46),'0c1c2b','182e44')
    for x,y,h in [(459,169,104),(477,188,158),(148,167,109),(47,178,146),(18,175,168)]:
        fir(x,y,h,'091829','14273b')
    return im
