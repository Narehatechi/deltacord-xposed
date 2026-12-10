import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/messages.txt", "w") as f:
    for m in list(re.finditer(r"Original name: MessagesConnected", src))[:2]:
        h = m.start()
        f.write(f"======== at {h}\n")
        f.write(src[h: h + 40000])
