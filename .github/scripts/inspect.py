"""Pulls the functions around some names out of Discord's decompiled code."""
import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
NAMES = ["useToastContainer", "ToastContainer", "AppToastContainer", "MessagesConnected", "HACK_fixModalInteraction", "switchAccountToken", "MultiAccount"]
for name in NAMES:
    hits = [m.start() for m in re.finditer(re.escape(name), src)][:12]
    with open(f"{out}/{name}.txt", "w") as f:
        f.write(f"{len(hits)} hits (first 12)\n")
        for h in hits:
            f.write("\n======== at %d\n" % h)
            f.write(src[max(0, h - 4000): h + 6000])
