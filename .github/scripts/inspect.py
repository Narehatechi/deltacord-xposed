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
    f.write(src[99351939 + 1000: 99351939 + 6500])
    show("profile body", r"\{[^{}\n]*'pronouns': null[^{}\n]*\}", 900, 3500, 8)
    show("theme_colors", r"\['theme_colors'\]", 700, 500, 4)
    show("profile_effect", r"'profile_effect\w*'", 300, 300, 8)
    show("collectibles write", r"\['collectibles'\] = |'collectibles': null", 500, 500, 6)
    show("USER_PROFILE route", r"'/users/@me/profile'|/profile/@me", 200, 200, 4)
