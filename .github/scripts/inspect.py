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
    show("CustomStatusSetting", r"\['CustomStatusSetting'\]", 200, 200, 4)
    show("StatusSetting", r"\['StatusSetting'\]", 200, 200, 3)
    show("customStatus def", r"'status', 'customStatus'|'customStatus'\)", 600, 600, 3)
    show("setCustomStatus fn", r"Original name: (setCustomStatus|updateCustomStatus|saveCustomStatus)\b", 0, 2500, 3)
    show("expiresAtMs", r"expiresAtMs'\s*:", 500, 600, 5)
    show("saveProfileChanges", r"Original name: (saveProfileChanges|saveAccountChanges|saveAccountRequest|saveGuildIdentityChanges|saveGuildIdentity\w*)", 0, 5000, 6)
    show("deco id", r"avatar_decoration_(sku_)?id", 1200, 1200, 6)
    show("effect id", r"profile_effect_(sku_)?id", 900, 900, 6)
    show("nameplate id", r"nameplate_(sku_)?id", 900, 900, 5)
    show("styles", r"display_name_styles|display_name_font_id", 700, 700, 6)
    show("clan", r"users/@me/clan|identity_guild_id", 700, 900, 5)
    show("USER_PROFILE", r"USER_PROFILE[A-Z_]*'\s*:|\['(ME_PROFILE|USER_PROFILE|GUILD_PROFILE|SET_GUILD_MEMBER)\w*'\]", 200, 300, 6)
