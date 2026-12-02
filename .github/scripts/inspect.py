"""Pulls Discord's toast code out of the decompiled bundle."""
import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
def dump(name, needle, before, after, limit=6):
    hits = [m.start() for m in re.finditer(re.escape(needle), src)][:limit]
    with open(f"{out}/{name}.txt", "w") as f:
        f.write(f"{len(hits)} hits\n")
        for h in hits:
            f.write("\n======== at %d\n" % h)
            f.write(src[max(0, h - before): h + after])
dump("useToastContainer-full", "Original name: useToastContainer", 200, 30000, 2)
dump("toast-store", "currentToastMap", 3000, 5000, 12)
dump("popToast", "Original name: popToast", 3000, 6000, 3)
dump("openToast", "'open'", 2000, 2000, 0)
for n in ["Original name: open,", "Original name: showToast", "Original name: openToast", "Original name: useToastStore"]:
    dump(re.sub(r"\W+", "_", n), n, 1500, 6000, 4)
