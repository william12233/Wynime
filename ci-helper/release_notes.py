"""Extract the user-facing list for one release tag."""

import re
import sys
from pathlib import Path


def release_notes(tag: str, changelog: str) -> str:
    if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?", tag):
        raise ValueError(f"無效的版本標籤 {tag}")
    heading = f"## {tag[1:]}"
    lines = changelog.splitlines()
    if lines.count(heading) != 1:
        raise ValueError(f"CHANGELOG.md 必須有且只有一個「{heading}」段落")
    items = []
    for line in lines[lines.index(heading) + 1:]:
        if line.startswith("## "):
            break
        if not line.strip():
            continue
        if not line.startswith("- ") or not line[2:].strip():
            raise ValueError(f"{heading} 每項更新須以「- 」開頭並包含內容")
        items.append("- " + line[2:].strip())
    if not items:
        raise ValueError(f"{heading} 缺少更新條列")
    return "\n".join(items)


if __name__ == "__main__":
    try:
        print(release_notes(sys.argv[1], Path("CHANGELOG.md").read_text(encoding="utf-8")))
    except ValueError as error:
        sys.exit(str(error))
