import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/rowfields2.txt", "w") as f:
    for n in ["roleColors", "primaryColor", "secondaryColor", "tagIconUrl", "avatarDecorationURL", "colorString'] =", "'roleIcon'] ="]:
        hits = [m.start() for m in re.finditer(re.escape(n), src)]
        f.write(f"== {n}: {len(hits)} hits\n")
        for h in hits[:10]:
            f.write("   " + src[max(0, h - 500): h + 300].replace("\n", " ")[:800] + "\n\n")
