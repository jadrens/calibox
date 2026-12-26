"""Convert simple 24x24 lobe-icons SVGs (paths, flat fills, userSpace linear gradients) to VectorDrawable."""
import sys
import xml.etree.ElementTree as ET

NS = '{http://www.w3.org/2000/svg}'
NAMED = {'gold': '#FFD700'}


def color(value, opacity=1.0):
    value = NAMED.get(value, value)
    if value.startswith('@'):
        return value
    value = value.lstrip('#')
    if len(value) == 3:
        value = ''.join(c * 2 for c in value)
    return '#%02X%s' % (round(opacity * 255), value.upper())


ARGS = {'m': 2, 'l': 2, 'h': 1, 'v': 1, 'c': 6, 's': 4, 'q': 4, 't': 2, 'a': 7, 'z': 0}


def normalize(d):
    """Re-serialise path data with explicit separators; Android misreads packed arc flags."""
    out, i, n = [], 0, len(d)

    def skip():
        nonlocal i
        while i < n and d[i] in ' ,\t\n\r':
            i += 1

    def number():
        nonlocal i
        skip()
        start = i
        if i < n and d[i] in '+-':
            i += 1
        while i < n and d[i].isdigit():
            i += 1
        if i < n and d[i] == '.':
            i += 1
            while i < n and d[i].isdigit():
                i += 1
        if i < n and d[i] in 'eE':
            i += 1
            if d[i] in '+-':
                i += 1
            while i < n and d[i].isdigit():
                i += 1
        assert i > start, d[start:start + 20]
        return d[start:i]

    def flag():
        nonlocal i
        skip()
        assert d[i] in '01', d[i:i + 20]
        i += 1
        return d[i - 1]

    command = None
    while True:
        skip()
        if i >= n:
            break
        if d[i].isalpha():
            command = d[i]
            i += 1
            out.append(command)
            if command in 'zZ':
                continue
        count = ARGS[command.lower()]
        values = []
        for k in range(count):
            values.append(flag() if command in 'aA' and k in (3, 4) else number())
        out.append(' '.join(values))
    return ' '.join(out)


def convert(src, mono):
    root = ET.parse(src).getroot()
    assert root.get('viewBox') == '0 0 24 24', root.get('viewBox')
    gradients = {}
    for g in root.iter(NS + 'linearGradient'):
        assert g.get('gradientUnits') == 'userSpaceOnUse' and not g.get('gradientTransform')
        stops = [(float(s.get('offset', 0)), color(s.get('stop-color'),
                  float(s.get('stop-opacity', 1)))) for s in g.iter(NS + 'stop')]
        gradients[g.get('id')] = (g.get('x1'), g.get('y1'), g.get('x2'), g.get('y2'), stops)
    assert not list(root.iter(NS + 'radialGradient')), 'radial gradients unsupported'
    default_fill = root.get('fill', '#000')
    default_rule = root.get('fill-rule')
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    xmlns:aapt="http://schemas.android.com/aapt"',
           '    android:width="24dp" android:height="24dp"',
           '    android:viewportWidth="24" android:viewportHeight="24">']
    for p in root.iter(NS + 'path'):
        fill = p.get('fill', default_fill)
        rule = p.get('fill-rule', default_rule)
        attrs = ['android:pathData="%s"' % normalize(p.get('d'))]
        if rule == 'evenodd':
            attrs.append('android:fillType="evenOdd"')
        if fill.startswith('url(#'):
            x1, y1, x2, y2, stops = gradients[fill[5:-1]]
            out.append('    <path %s>' % ' '.join(attrs))
            out.append('        <aapt:attr name="android:fillColor">')
            out.append('            <gradient android:type="linear" android:startX="%s"'
                       ' android:startY="%s" android:endX="%s" android:endY="%s">' % (x1, y1, x2, y2))
            for offset, c in stops:
                out.append('                <item android:offset="%g" android:color="%s"/>' % (offset, c))
            out.append('            </gradient>')
            out.append('        </aapt:attr>')
            out.append('    </path>')
        else:
            if fill == 'currentColor':
                fill = mono
            attrs.append('android:fillColor="%s"' % color(fill))
            out.append('    <path %s/>' % ' '.join(attrs))
    out.append('</vector>')
    return '\n'.join(out) + '\n'


if __name__ == '__main__':
    src, dst, mono = sys.argv[1], sys.argv[2], sys.argv[3]
    with open(dst, 'w') as f:
        f.write(convert(src, mono))
