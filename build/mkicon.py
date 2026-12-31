import cairocffi as cairo, math, sys
def icon(sz, path):
    s = cairo.ImageSurface(cairo.FORMAT_ARGB32, sz, sz); c = cairo.Context(s); c.scale(sz, sz)
    # rounded dark body
    r = 0.2; c.new_path()
    for (x, y, a) in ((1-r, r, -90), (1-r, 1-r, 0), (r, 1-r, 90), (r, r, 180)):
        c.arc(x, y, r, math.radians(a), math.radians(a+90))
    c.close_path(); g = cairo.LinearGradient(0, 0, 0, 1); g.add_color_stop_rgb(0, .13, .13, .14); g.add_color_stop_rgb(1, .02, .02, .02)
    c.set_source(g); c.fill()
    # lens rings
    for rad, col in ((.36, (.25, .25, .27)), (.33, (.04, .04, .05)), (.27, (.16, .16, .18)), (.245, (.02, .02, .03))):
        c.arc(.5, .52, rad, 0, 2*math.pi); c.set_source_rgb(*col); c.fill()
    g = cairo.RadialGradient(.44, .45, .01, .5, .52, .245); g.add_color_stop_rgb(0, .55, .12, .10); g.add_color_stop_rgb(.5, .16, .03, .05); g.add_color_stop_rgb(1, .02, .01, .03)
    c.arc(.5, .52, .235, 0, 2*math.pi); c.set_source(g); c.fill()
    # sub-pixel grid (super resolution hint)
    c.set_line_width(.012)
    for i in range(-2, 3):
        c.set_source_rgba(1, .2, .12, .85 if i == 0 else .35)
        c.move_to(.5 + i*.07, .40); c.line_to(.5 + i*.07, .64); c.stroke()
        c.move_to(.38, .52 + i*.07); c.line_to(.62, .52 + i*.07); c.stroke()
    c.arc(.42, .43, .035, 0, 2*math.pi); c.set_source_rgba(1, 1, 1, .55); c.fill()
    # red LED
    c.arc(.82, .16, .05, 0, 2*math.pi); c.set_source_rgb(1, .16, .1); c.fill()
    s.write_to_png(path)
icon(192, sys.argv[1] + '/mipmap-xxxhdpi-v4/ic_launcher.png'); icon(96, sys.argv[1] + '/mipmap-xhdpi-v4/ic_launcher.png')
