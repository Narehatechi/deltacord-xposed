import re, sys, collections
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
names = collections.Counter(re.findall(r"Original name: (\w*(?:Soundboard|VoicePanel|CallControl|ControlsDock|Dock|CallButton|ActionBar)\w*)", src))
with open(f"{out}/dock.txt", "w") as f:
    for n, c in sorted(names.items()):
        f.write(f"{n} {c}\n")
    f.write("\n\nSTRINGS:\n")
    for s in sorted(set(re.findall(r"'(\w*(?:Soundboard|VoicePanel)\w*)'", src)))[:200]:
        f.write(s + "\n")
