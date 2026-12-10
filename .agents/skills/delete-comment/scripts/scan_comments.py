import io
import json
import os
import re
import sys
import tokenize

EXTS = (".kt", ".kts", ".py", ".xml")
SKIP_DIRS = {"build", ".gradle", ".idea", ".git", ".agents", "docs", "luts"}


def scan_kotlin(text: str):
    comments = []
    i = 0
    n = len(text)
    line = 1
    while i < n:
        ch = text[i]
        if ch == "\n":
            line += 1
            i += 1
        elif text.startswith('"""', i):
            start_str = i + 3
            end_str = text.find('"""', start_str)
            if end_str == -1:
                end_str = n
            chunk = text[start_str:end_str]
            if "#version 300 es" in chunk:
                inner_line = line
                for raw_l in chunk.splitlines():
                    m = re.search(r"//.*", raw_l)
                    if m:
                        full = raw_l[:m.start()].strip() == ""
                        comments.append({
                            "line": inner_line,
                            "end_line": inner_line,
                            "full_line": full,
                            "text": m.group(0),
                        })
                    inner_line += 1
            line += chunk.count("\n")
            i = end_str + 3
        elif ch == '"':
            i += 1
            while i < n and text[i] != '"':
                if text[i] == "\\":
                    i += 2
                else:
                    if text[i] == "\n":
                        line += 1
                    i += 1
            i += 1
        elif ch == "'":
            i += 1
            while i < n and text[i] != "'":
                if text[i] == "\\":
                    i += 2
                else:
                    i += 1
            i += 1
        elif text.startswith("//", i):
            start_line = line
            j = text.find("\n", i)
            if j == -1:
                j = n
            ls = text.rfind("\n", 0, i) + 1
            full_line = text[ls:i].strip() == ""
            comments.append({
                "line": start_line,
                "end_line": start_line,
                "full_line": full_line,
                "text": text[i:j],
            })
            i = j
        elif text.startswith("/*", i):
            start_line = line
            ls = text.rfind("\n", 0, i) + 1
            full_line = text[ls:i].strip() == ""
            depth = 1
            j = i + 2
            while j < n and depth > 0:
                if text.startswith("/*", j):
                    depth += 1
                    j += 2
                elif text.startswith("*/", j):
                    depth -= 1
                    j += 2
                else:
                    if text[j] == "\n":
                        line += 1
                    j += 1
            comments.append({
                "line": start_line,
                "end_line": line,
                "full_line": full_line,
                "text": text[i:j],
            })
            i = j
        else:
            i += 1
    return comments


def scan_python(text: str):
    comments = []
    lines = text.splitlines()
    for tok in tokenize.generate_tokens(io.StringIO(text).readline):
        if tok.type == tokenize.COMMENT:
            sl = tok.start[0]
            full_line = lines[sl - 1][:tok.start[1]].strip() == ""
            comments.append({
                "line": sl,
                "end_line": sl,
                "full_line": full_line,
                "text": tok.string,
            })
    return comments


def scan_xml(text: str):
    comments = []
    for m in re.finditer(r"<!--.*?-->", text, re.S):
        sl = text.count("\n", 0, m.start()) + 1
        el = text.count("\n", 0, m.end()) + 1
        ls = text.rfind("\n", 0, m.start()) + 1
        full_line = text[ls:m.start()].strip() == ""
        comments.append({
            "line": sl,
            "end_line": el,
            "full_line": full_line,
            "text": m.group(0),
        })
    return comments


def main():
    root = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.getcwd())
    ratchet_path = os.path.join(root, "config", "comment-ratchet.json")
    ratchet_files = {}
    ratchet_total = 0
    if os.path.exists(ratchet_path):
        with open(ratchet_path, "r", encoding="utf-8") as rf:
            data = json.load(rf)
            ratchet_total = int(data.get("maxTotalComments", 0))
            ratchet_files = data.get("files", {})

    total_comments = 0
    total_shed_lines = 0
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
        for fn in sorted(filenames):
            if not fn.endswith(EXTS):
                continue
            fp = os.path.join(dirpath, fn)
            rel = os.path.relpath(fp, root).replace("\\", "/")
            with open(fp, "r", encoding="utf-8") as f:
                txt = f.read()
            if fn.endswith((".kt", ".kts")):
                cs = scan_kotlin(txt)
            elif fn.endswith(".py"):
                cs = scan_python(txt)
            else:
                cs = scan_xml(txt)
            if cs:
                shed = sum((c["end_line"] - c["line"] + 1) for c in cs if c["full_line"])
                total_comments += len(cs)
                total_shed_lines += shed
                allowed = ratchet_files.get(rel, 0)
                print(f"{rel} ({len(cs)} comments, ratchet={allowed}, est. {shed} full lines):")
                for c in cs:
                    snippet = c["text"].replace("\n", " ").strip()[:100]
                    print(f"  L{c['line']}: {snippet}")

    print(
        f"\nSUMMARY: {total_comments} comment(s) remaining "
        f"(ratchet maxTotalComments={ratchet_total}), est. {total_shed_lines} full line(s) sheddable."
    )


if __name__ == "__main__":
    main()
