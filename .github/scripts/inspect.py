import re, sys, collections
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/dock.txt", "w") as f:
    def show(title, needle, before, after, most=3):
        hits = [m.start() for m in re.finditer(needle, src)]
        f.write(f"\n\n######## {title}: {len(hits)} hits\n")
        last = -10**9
        n = 0
        for at in hits:
            if at - last < before + after: continue
            last = at; n += 1
            if n > most: break
            f.write(f"\n---- @{at}\n" + src[max(0, at - before): at + after])
    at = src.index("r4['theme_colors'] = r6;")
    f.write(src[at - 2500: at + 5500])
    for m in list(re.finditer(r"Original name: (getEffectIdFromSku|\w*ProfileEffect\w*(Payload|Body|Request|Write)\w*)", src))[:4]:
        f.write("\n\n====\n" + src[m.start(): m.start() + 1500])
    show("saveProfileChanges generator", r"USER_PROFILE_SETTINGS_SUBMIT'", 1500, 2500, 6)
