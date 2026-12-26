import re, sys, collections
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
with open(f"{out}/dock.txt", "w") as f:
    names = collections.Counter(re.findall(r"Original name: (\w*(?:Toast|FullWindowOverlay|AlertsContainer|AppRoot|PortalHost|OverlayContainer|GlobalOverlay)\w*)", src))
    for n, c in sorted(names.items()): f.write(f"{n} {c}\n")
    for needle in ["Original name: ToastContainer,", "Original name: AppToastContainer,", "Original name: ToastsContainer,"]:
        for m in list(re.finditer(re.escape(needle), src))[:2]:
            f.write(f"\n\n======== {needle}\n" + src[m.start(): m.start() + 7000])
    for word in ["AppToastContainer", "ToastContainer"]:
        for m in list(re.finditer(r"\b" + word + r"\b", src))[:14]:
            f.write(f"\n\n---- use of {word}\n" + src[max(0, m.start() - 700): m.start() + 500])
