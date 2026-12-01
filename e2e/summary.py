#!/usr/bin/env python3
"""Сводка E2E в аннотации запуска (читается без прав на журналы): упавшее — error, недоказанное — warning, все значения — частями.
Аргумент: метка (E2E | FLAGOFF)."""
import os, sys
tag = sys.argv[1] if len(sys.argv) > 1 else "E2E"
p = os.path.join(os.environ.get("OUT", "e2e_out"), "results.txt")
esc = lambda x: x.replace("%", "%25").replace("\r", " ").replace("\n", " ")
if not os.path.exists(p):
    print("::error title=%s::results.txt не создан — сценарий не дошёл до первой проверки" % tag)
    sys.exit(0)
rows = []
for l in open(p, encoding="utf-8"):
    st, sid, title, det = (l.rstrip("\n").split("\t") + ["", "", "", ""])[:4]
    rows.append((st, sid, title, det))
ok = [r for r in rows if r[0] == "OK"]; bad = [r for r in rows if r[0] == "FAIL"]; unp = [r for r in rows if r[0] == "UNPROVEN"]
for st, sid, title, det in bad[:10]:
    print("::error title=%s %s FAIL::%s | %s" % (tag, sid, esc(title), esc(det)[:900]))
for st, sid, title, det in unp[:5]:
    print("::warning title=%s %s НЕ ДОКАЗАНО::%s | %s" % (tag, sid, esc(title), esc(det)[:900]))
print("::notice title=%s ИТОГ::пройдено %d, упало %d, НЕ ДОКАЗАНО %d. Упали: %s. Не доказаны: %s" % (
    tag, len(ok), len(bad), len(unp), ", ".join(r[1] for r in bad) or "нет", ", ".join(r[1] for r in unp) or "нет"))
lines = ["%s %s | %s | %s" % (st, sid, title, det) for st, sid, title, det in sorted(rows, key=lambda r: (len(r[1]), r[1]))]
chunks, cur = [], ""
for l in lines:
    l = esc(l)[:650]
    if len(cur) + len(l) + 3 > 3000:
        chunks.append(cur); cur = ""
    cur += (("%0A" if cur else "") + l)
if cur:
    chunks.append(cur)
for i, c in enumerate(chunks[:8], 1):
    print("::notice title=%s ЗНАЧЕНИЯ %d/%d::%s" % (tag, i, len(chunks), c))
