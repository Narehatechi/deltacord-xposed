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
dump("MessagesConnected", "MessagesConnected", 6000, 3000, 4)
dump("HACK_fixModalInteraction", "HACK_fixModalInteraction", 3000, 1500, 8)
