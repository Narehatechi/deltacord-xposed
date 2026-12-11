import re, sys, collections
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
names = ["tagText","tagBackgroundColor","tagTextColor","colorString","roleColor","usernameColor","avatarURL","avatarDecoration","clanTag","nameplate","opTagText","usernameGradient","roleStyle","displayNameStyles","avatarShape","avatarSize","backgroundHighlight","gutterColor","authorNameColor","usernameIcon","roleIcon","connectionsRoleTag","tagType","isOp"]
with open(f"{out}/rowfields.txt", "w") as f:
    for n in names:
        hits = [m.start() for m in re.finditer("'" + n + "'", src)]
        f.write(f"== {n}: {len(hits)} hits\n")
        for h in hits[:3]:
            f.write("   " + src[max(0, h - 220): h + 160].replace("\n", " ")[:380] + "\n")
