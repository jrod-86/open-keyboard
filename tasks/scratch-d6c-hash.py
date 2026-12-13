# SPDX-License-Identifier: GPL-3.0-only
# Decision 6c: catalog SHA-256 fingerprints for apk + stickers branches (local only).
import hashlib, json, os, re, sys

HEX = re.compile(r"^[0-9a-f]{64}$")

def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def insert_after_line(lines, anchor_pred, new_line):
    """Insert new_line after the first line matching anchor_pred. Returns index or -1."""
    for i, ln in enumerate(lines):
        if anchor_pred(ln):
            lines.insert(i + 1, new_line)
            return i
    return -1

# ---------- APK branch ----------
apk_dir = r"C:\Users\jrodb\orca\workspaces\open-keyboard\O-Board-branch-apk"
store_path = os.path.join(apk_dir, "plugin-store.json")
store = json.load(open(store_path, encoding="utf-8"))
hashes = {}
missing = []
for p in store["plugins"]:
    apk_name = os.path.basename(p["download"])
    apk_path = os.path.join(apk_dir, apk_name)
    if os.path.isfile(apk_path):
        hashes[p["package"]] = sha256_file(apk_path)
    else:
        missing.append(apk_name)
print("APK missing files:", missing)
for k, v in hashes.items():
    print("APK", k, v)

with open(store_path, encoding="utf-8") as f:
    lines = f.read().splitlines()
# Insert "sha256" line after each "download" line, matching package order.
pkg_iter = iter(store["plugins"])
out = []
i = 0
while i < len(lines):
    ln = lines[i]
    out.append(ln)
    if '"download"' in ln:
        pkg = next(pkg_iter)
        h = hashes.get(pkg["package"])
        indent = ln[: len(ln) - len(ln.lstrip())]
        if h:
            out.append(indent + '"sha256": "%s",' % h)
        else:
            print("WARN: no hash for", pkg["package"], "- skipped")
    i += 1
with open(store_path, "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(out) + "\n")

# Validate
store2 = json.load(open(store_path, encoding="utf-8"))
assert len(store2["plugins"]) == len(store["plugins"]), "plugin count changed"
for old, new in zip(store["plugins"], store2["plugins"]):
    for k, v in old.items():
        assert new.get(k) == v, f"field {k} changed/dropped in {old['package']}"
    assert HEX.match(new.get("sha256", "")), f"bad sha256 in {new['package']}"
assert set(store2.keys()) == set(store.keys())
print("APK JSON validation: PASS (%d plugins)" % len(store2["plugins"]))

# ---------- Stickers branch ----------
stk_dir = r"C:\Users\jrodb\orca\workspaces\open-keyboard\O-Board-branch-stickers"
cat_path = os.path.join(stk_dir, "catalog.json")
cat = json.load(open(cat_path, encoding="utf-8"))
pack_hashes = {}
missing = []
n_files = 0
for p in cat["packs"]:
    entry = {}
    for field, key in (("zip", "sha256"), ("whatsapp", "wa_sha256")):
        fn = p.get(field)
        if not fn:
            continue
        path = os.path.join(stk_dir, fn)
        if os.path.isfile(path):
            entry[key] = sha256_file(path)
            n_files += 1
        else:
            missing.append(fn)
            print("MISSING:", p["id"], field, fn)
    pack_hashes[p["id"]] = entry

with open(cat_path, encoding="utf-8") as f:
    lines = f.read().splitlines()
cur = None
out = []
for ln in lines:
    out.append(ln)
    stripped = ln.strip()
    if stripped.startswith('"id"'):
        m = re.search(r'"id"\s*:\s*"([^"]+)"', stripped)
        if m:
            cur = m.group(1)
    elif cur and '"zip"' in stripped and '"wa_zip"' not in stripped:
        h = pack_hashes[cur].get("sha256")
        if h:
            indent = ln[: len(ln) - len(ln.lstrip())]
            out.append(indent + '"sha256": "%s",' % h)
    elif cur and '"whatsapp"' in stripped:
        h = pack_hashes[cur].get("wa_sha256")
        if h:
            indent = ln[: len(ln) - len(ln.lstrip())]
            out.append(indent + '"wa_sha256": "%s",' % h)
with open(cat_path, "w", encoding="utf-8", newline="\n") as f:
    f.write("\n".join(out) + "\n")

# Validate
cat2 = json.load(open(cat_path, encoding="utf-8"))
assert len(cat2["packs"]) == len(cat["packs"]), "pack count changed"
assert set(cat2.keys()) == set(cat.keys()), "top-level keys changed"
n_sha = 0
for old, new in zip(cat["packs"], cat2["packs"]):
    for k, v in old.items():
        assert new.get(k) == v, f"field {k} changed/dropped in {old['id']}"
    assert new.get("sha256") and HEX.match(new["sha256"]), f"bad sha256 in {new['id']}"
    n_sha += 1
    if "whatsapp" in old:
        assert new.get("wa_sha256") and HEX.match(new["wa_sha256"]), f"bad wa_sha256 in {new['id']}"
        n_sha += 1
print("Stickers JSON validation: PASS (%d packs, %d hash fields, %d files hashed)" % (len(cat2["packs"]), n_sha, n_files))
print("MISSING total:", missing)