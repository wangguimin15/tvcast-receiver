#!/usr/bin/env python3
"""Apply a unified diff without requiring git.

Usage: python apply_patch.py <patch-file> [target-dir]

Supports the plain unified-diff subset produced by difflib/git:
    --- a/<path>
    +++ b/<path>
    @@ -old_start,old_len +new_start,new_len @@
"""

import os
import sys


def parse(path):
    entries = []
    cur = None

    def flush():
        if cur and cur.get("new") and cur.get("hunks"):
            entries.append(cur)

    with open(path, "r", encoding="utf-8", errors="replace") as fh:
        for line in fh:
            line = line.rstrip("\n")
            if line.startswith("--- "):
                flush()
                cur = {"old": line[4:].strip(), "new": None, "hunks": []}
            elif line.startswith("+++ ") and cur is not None:
                cur["new"] = line[4:].strip()
            elif line.startswith("@@") and cur is not None:
                cur["hunks"].append({"header": line, "body": []})
            elif cur is not None and cur["hunks"]:
                cur["hunks"][-1]["body"].append(line)
    flush()
    return entries


def target_path(entry):
    p = entry["new"]
    if p.startswith("b/"):
        p = p[2:]
    return p.replace("/", os.sep)


def hunk_start(header):
    spec = header.split("@@")[1].strip()
    return int(spec.split(" ")[0].split(",")[0].lstrip("-"))


def apply_file(entry, base):
    rel = target_path(entry)
    full = os.path.join(base, rel)
    if not os.path.exists(full):
        raise SystemExit("missing target file: " + full)

    with open(full, "r", encoding="utf-8", errors="replace", newline="") as fh:
        text = fh.read()
    lines = text.replace("\r\n", "\n").split("\n")

    offset = 0
    for hunk in entry["hunks"]:
        idx = max(0, hunk_start(hunk["header"]) - 1 + offset)
        for line in hunk["body"]:
            if line == "":
                continue
            tag, body = line[0], line[1:]
            if tag == " ":
                if lines[idx].rstrip("\r") != body:
                    raise SystemExit(
                        "context mismatch in %s at line %d: %r != %r"
                        % (rel, idx + 1, lines[idx], body)
                    )
                idx += 1
            elif tag == "-":
                if lines[idx].rstrip("\r") != body:
                    raise SystemExit(
                        "delete mismatch in %s at line %d: %r != %r"
                        % (rel, idx + 1, lines[idx], body)
                    )
                del lines[idx]
                offset -= 1
            elif tag == "+":
                lines.insert(idx, body)
                idx += 1
                offset += 1

    with open(full, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(lines))
    print("patched", rel)


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    patch_file = sys.argv[1]
    base = sys.argv[2] if len(sys.argv) > 2 else "."
    entries = parse(patch_file)
    if not entries:
        raise SystemExit("no file entries found in patch")
    for entry in entries:
        apply_file(entry, base)


if __name__ == "__main__":
    main()
