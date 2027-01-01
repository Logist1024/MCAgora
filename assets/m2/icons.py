"""The two gables, cut brass and faceted trail markers of Agora."""
from pixels import Image

INK, ROCK, SLATE, MIST, ICE = '0b1420','1b2832','435668','849bb1','c9e4eb'
WOOD, OAK, BRASS, GOLD, LIGHT = '613c30','ab6233','d48c3e','e9b85f','ffedaa'
FIR, PINE, JADE, MINT = '164457','298579','53c9aa','adf7cd'
PAPER, WHITE, RED, CORAL = 'e6cd98','fff7db','aa3c40','ef776f'


def jewel(im, x, y, r, colors):
    for a, b, c in ((-1,-1,0),(-1,1,1),(1,-1,2),(1,1,3)):
        im.poly(colors[c], (x,y), (x+a*r,y), (x,y+b*r))
    im.point(x-1,y-1,WHITE)


def tile(im, x, y, u, v, colors, cut=1):
    top, face, side = colors
    im.bevel(x,y,u,v,cut,side)
    im.bevel(x,y,u-1,v-2,cut,face)
    im.box(x+cut,y,u-cut,y,top)
    im.box(x,y+cut,x,y+cut+1,top)


def badge(im, shape, colors):
    im.bevel(2,2,21,21,4,WOOD)
    im.bevel(2,2,21,19,4,BRASS)
    im.bevel(2,2,20,18,4,GOLD)
    im.bevel(3,3,20,18,3,ROCK)
    im.path(LIGHT,(3,7),(3,5),(6,2),(13,2))
    im.bevel(4,4,19,17,3,colors[2])
    for path in shape:
        im.path(INK,*[(x,y+1) for x,y in path],width=4)
    for path in shape:
        im.path(colors[1],*path,width=3)
    for path in shape:
        im.path(colors[0],*[(x-1,y-1) for x,y in path])


def icon(name):
    im = Image()
    b, l, p, dot, s = im.box, im.path, im.poly, im.point, im.bevel
    brass = (LIGHT,GOLD,BRASS)
    mint = (MINT,JADE,FIR)
    silver = (WHITE,ICE,SLATE)
    gem = (MINT,JADE,PINE,FIR)

    if name == 'crest':
        # A town gate: twin stepped gables frame an emerald trail marker.
        p(FIR,(2,7),(11,2),(21,7),(20,16),(12,22),(3,16))
        for tone, dy, width in ((WOOD,1,3),(GOLD,0,3),(LIGHT,-1,1)):
            l(tone,(3,15+dy),(3,9+dy),(7,4+dy),(12,10+dy),
              (16,4+dy),(20,9+dy),(20,15+dy),width=width)
        l(BRASS,(3,15),(11,21),(12,21),(20,15),width=2)
        l(LIGHT,(3,14),(9,18))
        b(6,10,7,14,JADE); b(16,10,17,14,JADE)
        jewel(im,12,14,4,gem)
        b(11,1,12,4,GOLD); b(10,2,13,2,LIGHT)
    elif name == 'book':
        s(2,3,20,21,2,WOOD); b(4,4,19,20,OAK)
        s(3,15,20,19,1,LIGHT); b(5,17,20,17,'c69860')
        tile(im,2,2,20,15,(BRASS,'9b4c2b',WOOD))
        b(4,3,5,15,'773a2d'); b(6,3,6,14,BRASS)
        for y in [4,11]:
            b(2,y,6,y+1,GOLD); b(2,y,4,y,LIGHT)
        b(8,4,18,12,GOLD); b(9,5,17,11,FIR)
        jewel(im,13,8,3,gem)
        b(13,15,16,21,RED); b(13,15,14,20,CORAL); b(14,21,15,21,None)
    elif name == 'shop':
        b(3,8,20,20,WOOD); b(4,9,19,18,OAK); b(6,10,17,17,ROCK)
        b(3,17,20,18,GOLD); b(3,17,18,17,LIGHT); b(3,19,20,20,OAK)
        for x, c in [(8,JADE),(11,CORAL),(15,GOLD)]:
            b(x-1,14,x+1,16,c); dot(x,13,MINT); dot(x-1,14,WHITE)
        for i in range(5):
            x = 2+i*4
            color, shade, hi = (CORAL,RED,'ffb088') if i%2==0 else (PAPER,BRASS,WHITE)
            p(color,(4+i*3,4),(7+i*3,4),(x+3,9),(x,9))
            s(x,8,x+3,11,1,shade); b(x,8,x+3,9,color); b(x,7,x+2,7,hi)
        tile(im,3,2,20,5,brass)
    elif name == 'home':
        b(4,9,19,20,WOOD); b(5,10,18,18,PAPER); b(4,19,19,20,SLATE)
        b(16,3,18,7,OAK); b(15,2,19,3,MIST)
        p(PAPER,(4,11),(11,4),(12,4),(19,11))
        for y, c in [(5,WOOD),(3,PINE),(2,JADE)]:
            l(c,(2,y+8),(11,y),(12,y),(21,y+8),width=2)
        l(MINT,(3,8),(11,1),(12,1))
        b(10,13,14,20,WOOD); b(11,14,13,20,OAK); dot(13,17,GOLD)
        b(6,13,8,16,BRASS); b(6,13,7,15,LIGHT); b(11,8,12,10,FIR)
        s(15,16,21,20,2,PINE); s(16,15,20,18,1,JADE); dot(17,16,MINT)
        b(9,20,15,21,MIST)
    elif name == 'wallet':
        s(2,6,20,21,2,WOOD); s(3,7,18,10,1,INK)
        for x,y in [(14,1),(9,3)]:
            s(x-4,y,x+4,y+9,2,OAK); s(x-4,y,x+4,y+7,2,LIGHT)
            s(x-3,y+1,x+3,y+7,2,GOLD); b(x-1,y+2,x+1,y+5,BRASS); dot(x,y+3,LIGHT)
        tile(im,2,9,20,21,('e19354','ad552e',WOOD),2)
        for x in range(5,19,3):
            dot(x,11,GOLD); dot(x,18,BRASS)
        tile(im,13,12,21,18,brass)
        b(15,13,18,15,WOOD); b(15,13,17,14,JADE); dot(15,13,MINT)
    elif name == 'mail':
        tile(im,2,5,21,19,(WHITE,PAPER,BRASS))
        l(OAK,(2,16),(11,10),(21,16))
        p(LIGHT,(2,6),(21,6),(12,14),(11,14))
        l(BRASS,(2,6),(11,14),(12,14),(21,6),width=2)
        l(WHITE,(2,5),(11,13),(12,13),(21,5))
        s(9,10,14,15,1,FIR); s(9,10,14,13,1,'51badd'); b(10,11,11,11,ICE)
    elif name == 'quest':
        b(6,4,19,18,BRASS); b(7,4,18,18,PAPER); b(7,4,14,17,LIGHT)
        tile(im,4,2,20,6,(WHITE,PAPER,BRASS)); b(17,3,18,4,OAK)
        tile(im,3,16,18,20,(WHITE,PAPER,BRASS)); b(4,17,5,18,OAK)
        for x,y in [(14,8),(11,10),(13,12)]:
            b(9,y,x,y,OAK)
        b(13,15,16,21,RED); s(12,12,17,17,1,RED); s(12,12,17,15,1,CORAL)
        dot(14,13,LIGHT); dot(15,14,GOLD)
    elif name == 'compass':
        s(9,1,14,5,1,GOLD); b(11,2,12,3,INK)
        s(2,4,21,22,5,WOOD); s(2,4,21,20,5,BRASS); s(2,4,20,19,5,LIGHT)
        s(4,5,19,19,4,FIR)
        l(JADE,(6,12),(17,12)); l(JADE,(12,7),(12,17))
        p(CORAL,(16,7),(13,14),(9,11)); p(RED,(16,7),(13,14),(11,12))
        p(ICE,(7,17),(9,11),(13,14)); p(MIST,(7,17),(11,12),(13,14))
        b(11,11,12,12,WHITE)
    elif name == 'guild':
        p('283f80',(5,4),(18,4),(18,17),(12,22),(11,22),(5,17))
        p('4865bb',(6,5),(16,5),(16,16),(11,20),(6,16))
        l(GOLD,(5,4),(5,17),(11,22),(12,22),(18,17),(18,4))
        tile(im,2,2,21,5,brass); b(7,2,8,5,SLATE); b(15,2,16,5,SLATE)
        p(GOLD,(8,10),(10,12),(12,8),(14,12),(16,10),(15,15),(9,15))
        b(9,14,14,14,LIGHT); dot(12,12,WHITE)
    elif name == 'back':
        points = [(10,5),(3,11),(10,17),(10,14),(16,14),(20,17),(20,13),(17,9),(10,9)]
        p(WOOD,*[(x,y+2) for x,y in points]); p(GOLD,*points)
        l(LIGHT,(3,11),(10,5)); b(10,9,16,9,LIGHT); b(10,14,16,14,BRASS)
    elif name == 'close':
        badge(im,[[(8,7),(15,14)],[(8,14),(15,7)]],('ffcf9a',CORAL,'632f3d'))
    elif name == 'confirm':
        badge(im,[[(7,11),(10,14),(17,7)]],mint)
    elif name in ['plus','minus']:
        paths = [[(7,11),(16,11)]]
        if name == 'plus':
            paths.append([(12,7),(12,15)])
        badge(im,paths,mint if name=='plus' else (LIGHT,GOLD,WOOD))
    elif name == 'disabled':
        s(5,2,18,16,4,SLATE); s(6,2,17,14,3,ICE); s(8,5,15,14,2,INK)
        tile(im,3,10,20,21,(ICE,MIST,SLATE),2)
        s(10,12,13,15,1,ROCK); b(11,15,12,17,ROCK)
    elif name == 'wait':
        for y in [3,18]:
            tile(im,4,y,19,y+3,brass)
        for a, c in [(0,MIST),(1,ICE)]:
            l(c,(6+a,7),(10+a,11),(6+a,17))
            l(c,(17-a,7),(13-a,11),(17-a,17))
        b(9,8,14,8,LIGHT); b(10,9,13,9,GOLD); b(11,10,12,12,BRASS); dot(11,14,GOLD)
        p(GOLD,(8,17),(11,15),(13,15),(16,17)); b(10,16,13,16,LIGHT)
    elif name == 'selected':
        s(2,2,21,21,2,JADE); s(4,4,19,19,1,FIR)
        l(MINT,(2,8),(2,4),(4,2),(12,2)); l(PINE,(21,10),(21,19),(19,21),(5,21))
        l(PINE,(6,12),(10,16),(17,9),width=3); l(MINT,(6,11),(10,15),(17,8),width=3)
        b(5,10,6,10,WHITE); b(16,7,18,7,WHITE)
    elif name == 'grass':
        p(WOOD,(2,8),(21,8),(21,17),(12,21),(2,17))
        p(OAK,(2,8),(11,10),(11,21),(2,17))
        p(PINE,(2,7),(21,7),(21,12),(12,16),(2,12))
        p('72b950',(2,7),(11,10),(11,16),(2,12))
        p('abdb72',(2,7),(11,3),(12,3),(21,7),(12,11),(11,11))
        for x,y in [(7,6),(11,8),(15,5)]:
            b(x,y,x+1,y,'72b950')
        b(4,7,6,7,LIGHT); b(4,15,5,15,BRASS); b(8,17,9,17,WOOD); dot(19,15,OAK)
    elif name == 'here':
        s(3,16,20,22,3,PINE); s(3,16,20,20,2,MINT); s(5,17,18,19,1,FIR)
        s(5,2,18,13,4,BRASS); p(BRASS,(6,11),(17,11),(12,18),(11,18))
        s(5,2,17,12,3,GOLD); l(LIGHT,(5,9),(5,6),(9,2),(13,2))
        s(8,5,15,11,2,FIR); jewel(im,12,8,3,gem)
    elif name == 'bread':
        s(2,6,21,18,4,WOOD); s(2,5,21,16,4,OAK); s(2,5,20,14,4,BRASS)
        s(3,5,19,12,3,GOLD); l(LIGHT,(3,10),(3,8),(6,5),(16,5))
        for x in [8,13,18]:
            l(OAK,(x,6),(x-2,8),(x-2,10),width=2); l(LIGHT,(x+1,6),(x-1,8),(x-1,10))
        b(6,13,8,13,GOLD); b(15,14,17,14,GOLD); dot(17,12,LIGHT)
    elif name == 'border':
        s(1,1,22,22,2,ROCK); s(2,2,21,21,2,'314653'); s(3,3,20,20,2,ROCK)
        l(SLATE,(1,7),(1,3),(3,1),(7,1)); l(SLATE,(22,16),(22,20),(20,22),(16,22))
        jewel(im,12,12,3,(BRASS,OAK,WOOD,ROCK))
    elif name == 'sound':
        p(BRASS,(3,9),(6,9),(12,4),(12,20),(6,15),(3,15))
        p(GOLD,(3,9),(6,9),(11,5),(11,17),(6,14),(3,14))
        b(3,9,5,10,LIGHT); l(LIGHT,(7,9),(11,5)); b(6,10,6,14,OAK)
        for x,y in [(15,9),(18,6)]:
            l(JADE,(x,y),(x+2,y+2),(x+2,22-y),(x,24-y),width=2); dot(x-1,y-1,MINT)
    elif name == 'all':
        for i,c in enumerate([brass,mint,silver,('ecd7ff','b79af3','6d588e')]):
            x,y = 3 + i%2*10,3 + i//2*10
            tile(im,x,y,x+7,y+7,c,2)
    elif name == 'star':
        p('6d508c',(12,2),(15,9),(22,12),(15,15),(12,22),(9,15),(2,12),(9,9))
        p('b79af3',(12,1),(14,9),(21,11),(14,13),(12,20),(9,13),(2,11),(9,9))
        jewel(im,12,11,4,(WHITE,'e6cef9','cea5ea','875abd'))
        for x,y in [(5,5),(18,18)]:
            b(x-1,y,x+1,y,LIGHT); b(x,y-1,x,y+1,LIGHT)
    else:
        raise ValueError(name)
    im.outline(INK)
    return im


def atlas(icons):
    im = Image(928,632,'101820')
    for n, image in enumerate(icons.values()):
        x, y = 24 + n%6*148, 24 + n//6*148
        im.bevel(x,y,x+139,y+139,9,SLATE)
        im.bevel(x+2,y+2,x+137,y+137,8,'293a46')
        im.bevel(x+6,y+6,x+133,y+133,6,ROCK)
        im.stamp(image,x+10,y+10,5)
    return im
