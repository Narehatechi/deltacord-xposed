import re, sys
src = open(sys.argv[1], encoding="utf-8", errors="replace").read()
out = sys.argv[2]
def dump(name, needle, before, after, limit=4):
    hits = [m.start() for m in re.finditer(re.escape(needle), src)][:limit]
    with open(f"{out}/{name}.txt", "w") as f:
        f.write(f"{len(re.findall(re.escape(needle), src))} hits total\n")
        for h in hits:
            f.write("\n======== at %d\n" % h)
            f.write(src[max(0, h - before): h + after])
for n in ["Original name: NativeStackNavigator", "createNativeStackNavigator", "Original name: StackNavigator", "createStackNavigator", "CardStyleInterpolators", "animationDuration", "slide_from_right", "Original name: createNavigatorFactory", "Original name: useNavigationBuilder"]:
    dump(re.sub(r"\W+", "_", n), n, 1500, 4000)
