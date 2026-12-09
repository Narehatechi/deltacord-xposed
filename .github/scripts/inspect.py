import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/messages.txt", "w") as f:
    for m in list(re.finditer(r"Original name: MessagesConnected", src))[:3]:
        h = m.start()
        # The file path Metro records for the module, near the function.
        window = src[max(0, h - 60000): h + 60000]
        paths = sorted(set(re.findall(r"'([\w/.-]*Messages[\w/.-]*\.tsx?)'", window)))
        f.write(f"======== at {h}\npaths near: {paths}\n")
        f.write(src[max(0, h - 800): h + 7000])
    f.write("\n\nALL paths with messages/native: " + str(sorted(set(re.findall(r"'(modules/messages/native/[\w/.-]+)'", src)))[:80]))
    for m in list(re.finditer(r"HACK_fixModalInteraction", src))[:6]:
        f.write("\n======== HACK at %d\n" % m.start())
        f.write(src[max(0, m.start() - 1500): m.start() + 600])
