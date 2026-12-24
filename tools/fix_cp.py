import io

p = "plugins/devkit/packages/devkit.js"
s = io.open(p, encoding="utf-8").read()

bad = '-cp "$CP" -d "$CLASSES"'
good = '-cp \\"$CP\\" -d \\"$CLASSES\\"'

n = s.count(bad)
if n != 1:
    print("WARN count=", n)

s = s.replace(bad, good)
io.open(p, "w", encoding="utf-8").write(s)
print("replaced", n)
