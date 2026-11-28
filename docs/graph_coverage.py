"""Coverage audit: compare the Graphify AST graph of ForgeMind against the unified docs.

Lists user-facing surface (UI composables, enums, services, clients, managers, tools) and flags
items whose identifier (or a humanized form) does not appear in README.md + docs/*.md.
"""
import json
import re
import pathlib
from collections import defaultdict

ROOT = pathlib.Path(__file__).resolve().parents[1]
GRAPH = ROOT / "docs" / "graphify" / "graph.json"
if not GRAPH.exists():
    GRAPH = ROOT / "graphify-out" / "graph.json"

g = json.loads(GRAPH.read_text(encoding="utf-8"))
doc_paths = [
    ROOT / "README.md",
    ROOT / "docs" / "FORGEMIND_MASTER_MAP.md",
    ROOT / "docs" / "GRAPHIFY_ARCHITECTURE.md",
    ROOT / "docs" / "TOOLS.md",
    ROOT / "docs" / "UI_BUTTONS_AND_SCREENS_MAP.md",
    ROOT / "docs" / "TERMUX_SETUP.md",
]
docs = "\n".join(p.read_text(encoding="utf-8").lower() for p in doc_paths if p.exists())

UI_SUFFIX = re.compile(r"(Pane|Dialog|Screen|Card|Sheet|Bar|Strip|Panel|Viewer|Picker|Menu|Drawer|Row|Section|Editor)\(\)$")
CLASS_HINT = re.compile(r"(Service|Client|Manager|Server|Scanner|Controller|Engine|Bridge|Parser|Receiver|Compactor|Router|Shell|Recorder|Policy|Worker)$")


def humanize(label: str) -> list[str]:
    base = label.rstrip("()")
    words = re.sub(r"([a-z0-9])([A-Z])", r"\1 \2", base).replace("_", " ").lower()
    return [base.lower(), words]


def mentioned(label: str) -> bool:
    return any(h and h in docs for h in humanize(label))


buckets = defaultdict(list)
for n in g["nodes"]:
    lab = n.get("label", "")
    src = (n.get("source_file") or "").replace("\\", "/")
    if "com/forgemind/" not in src:
        continue
    if UI_SUFFIX.search(lab) and "Preview" not in lab:
        buckets["ui"].append((lab, src))
    elif CLASS_HINT.search(lab) and lab[:1].isupper():
        buckets["classes"].append((lab, src))

enum_re = re.compile(r"enum class (\w+)[^{]*\{(.*?)(?:;|\n\})", re.S)
for kt in (ROOT / "app/src/main/java/com/forgemind/app").rglob("*.kt"):
    txt = kt.read_text(encoding="utf-8")
    for m in enum_re.finditer(txt):
        entries = re.findall(r"^\s*([A-Z][A-Z0-9_]+)\s*(?:\(|,|$)", m.group(2), re.M)
        for e in entries:
            buckets["enum:" + m.group(1)].append((e, str(kt.relative_to(ROOT))))

total_items = 0
total_missing = 0
for key in sorted(buckets):
    items = sorted(set(buckets[key]))
    missing = [lab for lab, _ in items if not mentioned(lab)]
    total_items += len(items)
    total_missing += len(missing)
    print(f"\n### {key}: {len(items)} total, {len(missing)} not in docs")
    for lab in missing:
        print("  -", lab)

print(f"\n=== SUMMARY: {total_items - total_missing}/{total_items} documented ({total_missing} missing) ===")
