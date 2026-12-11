import re, sys, collections
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/dock.txt", "w") as f:
    names = collections.Counter(re.findall(r"Original name: (\w*(?:Camera|Video|Mute|Screenshare|Share|Stream|Activit|Effect|Soundboard|Audio|Speaker|HangUp|Disconnect)\w*Button\w*)", src))
    for n, c in sorted(names.items()): f.write(f"{n} {c}\n")
    for needle in ["Original name: ChannelCallActionBar", "Original name: DockSoundboardButton", "Original name: ActionBar,"]:
        for m in list(re.finditer(re.escape(needle), src))[:1]:
            f.write(f"\n\n======== {needle}\n" + src[m.start(): m.start() + 9000])
