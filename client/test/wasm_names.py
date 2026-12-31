"""What the numbers in a profile of the game mean ("wasm-function[123]"). The site has no names in it; the build keeps them in three files:
  <build>/build/engine/classes263.wasm.funcmap                                  a function of the site -> its number in the first link
  <build>/target_teavm_263/javascript-wasm-gc/wasm-gc/classes263.wasm           that first link: where each function lies
  ... /classes263.wasm.teadbg                                                   what lies there (TeaVM: backend/wasm/debug/DebugLinesBuilder)
  python wasm_names.py <build folder> <names.json>      do it right after the build: the next one overwrites all three."""
import bisect
import json
import sys
from pathlib import Path


def leb(d, p):
    r = s = 0
    while True:
        b = d[p]
        p += 1
        r |= (b & 127) << s
        s += 7
        if b < 128:
            return r, p


def bodies(d):
    """[(start, end) of each function of its own, as places in the file]"""
    p, out = 8, []
    while p < len(d):
        kind = d[p]
        n, q = leb(d, p + 1)
        if kind == 10:
            count, x = leb(d, q)
            for _ in range(count):
                size, x = leb(d, x)
                out.append((x, x + size))
                x += size
        p = q + n
    return out


def sections(t):
    p, out = 5, {}
    while p < len(t):
        name = t[p + 1:p + 1 + t[p]].decode()
        n, q = leb(t, p + 1 + t[p])
        out[name] = t[q:q + n]
        p = q + n
    return out


def pairs(d):
    p, out = 0, []
    while p < len(d):
        a, p = leb(d, p)
        b, p = leb(d, p)
        out.append((a, b))
    return out


def methods(t):
    """[(address, end, "package.Class.method")]: every function of the first link the table knows."""
    s = sections(t)
    d, p, strings = s["teavm_str"], 0, []
    while p < len(d):
        n, p = leb(d, p)
        end = p                                                 # (the length counts characters, the text is UTF-8)
        for _ in range(n):
            end += 1 if d[end] < 128 else 2 if d[end] < 224 else 3
        strings.append(d[p:end].decode(errors="replace"))
        p = end
    classes = [strings[name] for _, name in pairs(s["teavm_cls"])]
    names = [f"{classes[c]}.{strings[m]}" for c, m in pairs(s["teavm_mtd"])]
    d, p, address, deep, out, first, at = s["teavm_line"], 0, 0, 0, [], None, 0
    while p < len(d):
        cmd = d[p]
        p += 1
        if cmd == 0:                                            # a function starts, or one put into it
            m, p = leb(d, p)
            if deep == 0:
                first, at = m, address
            deep += 1
        elif cmd == 1:
            if deep == 1:
                out.append((at, address, names[first]))
            deep = max(0, deep - 1)
        elif cmd in (2, 3, 4):
            v, p = leb(d, p)
            if cmd == 4:
                address += v
        else:
            address += (cmd - 10) % 32
    return out


def names(build):
    build = Path(build)
    link = build / "target_teavm_263/javascript-wasm-gc/wasm-gc"
    funcs = bodies((link / "classes263.wasm").read_bytes())
    known = methods((link / "classes263.wasm.teadbg").read_bytes())
    starts = [a for a, _ in funcs]

    best = {}
    for a, end, name in known:                                  # the table's addresses are places in the file, one byte before the function's own
        i = bisect.bisect_right(starts, a + 1) - 1
        if i >= 0 and a + 1 < funcs[i][1] and end + 1 <= funcs[i][1]:
            best[i] = name
    if len(best) < .95 * len(known):
        raise SystemExit(f"only {len(best)} of {len(known)} functions lie where the table says")
    out = {}
    for line in (build / "build/engine/classes263.wasm.funcmap").read_text().splitlines():
        here, there = line.split(":", 1)
        out[here] = best.get(int(there), "#" + there) if there.isdigit() else there
    return out, len(best), len(known)


if __name__ == "__main__":
    table, placed, known = names(sys.argv[1])
    Path(sys.argv[2]).write_text(json.dumps(table))
    print(f"{placed} of {known} functions lie where the table says; {sum(not v.startswith('#') for v in table.values())} of {len(table)} of the site have a name")
