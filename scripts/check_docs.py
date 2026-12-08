#!/usr/bin/env python3
"""Проверка документации: ссылки, legacy-утверждения и счётчики тестов."""

from __future__ import annotations

import re
import sys
from pathlib import Path

LINK_RE = re.compile(r"!?\[[^\]]*\]\(\s*(<[^>]+>|[^)\s]+)(?:\s+[\"'][^\"']*[\"'])?\s*\)")
LEGACY_RE = re.compile(r"OpenGL\s*3\.3|3\.3\s*Core|340\s+тест|338\s+тест", re.IGNORECASE)
COUNTS_RE = re.compile(r"<!--\s*test-counts:\s*(.*?)\s*-->")


def markdown_files(root: Path) -> list[Path]:
    files = [root / "README.md"]
    files.extend(sorted((root / "docs").rglob("*.md")))
    return [p for p in files if p.is_file()]


def without_code_fences(text: str) -> str:
    out = []
    fenced = False
    for line in text.splitlines():
        if line.lstrip().startswith("```"):
            fenced = not fenced
            out.append("")
            continue
        out.append("" if fenced else line)
    return "\n".join(out)


def check_links(root: Path, files: list[Path]) -> list[str]:
    errors: list[str] = []
    for path in files:
        text = without_code_fences(path.read_text(encoding="utf-8"))
        for match in LINK_RE.finditer(text):
            target = match.group(1).strip()
            if target.startswith("<") and target.endswith(">"):
                target = target[1:-1].strip()
            if not target or target.startswith("#"):
                continue
            low = target.lower()
            if low.startswith(("http://", "https://", "mailto:", "tel:", "data:")):
                continue
            if target.startswith("/"):
                errors.append(f"{path.relative_to(root)}: абсолютная ссылка не проверяется: {target}")
                continue
            resolved = (path.parent / target.split("#", 1)[0]).resolve()
            try:
                resolved.relative_to(root)
            except ValueError:
                errors.append(f"{path.relative_to(root)}: ссылка выходит за пределы репозитория: {target}")
                continue
            if not resolved.exists():
                errors.append(f"{path.relative_to(root)}: битая ссылка: {target}")
    return errors


def check_legacy(root: Path) -> list[str]:
    errors: list[str] = []
    targets = [root / "README.md", *sorted((root / "docs" / "engine").glob("*.md"))]
    for path in targets:
        if not path.is_file():
            continue
        for lineno, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            # Упоминания в обратных кавычках — это примеры/описание проверки,
            # а не утверждение о фактическом состоянии.
            without_code = re.sub(r"`[^`]*`", "", line)
            if LEGACY_RE.search(without_code):
                errors.append(f"{path.relative_to(root)}:{lineno}: legacy-утверждение: {line.strip()}")
    return errors


def parse_counts(status: Path) -> tuple[dict[str, int], list[str]]:
    errors: list[str] = []
    text = status.read_text(encoding="utf-8")
    match = COUNTS_RE.search(text)
    if not match:
        return {}, [f"{status.name}: не найден блок <!-- test-counts: ... -->"]
    counts: dict[str, int] = {}
    for item in match.group(1).split(","):
        item = item.strip()
        if not item:
            continue
        key, sep, value = item.partition("=")
        if not sep or not value.strip().isdigit():
            errors.append(f"{status.name}: некорректный элемент test-counts: {item!r}")
            continue
        counts[key.strip()] = int(value.strip())
    if "total" not in counts:
        errors.append(f"{status.name}: в test-counts отсутствует total")
    elif sum(v for k, v in counts.items() if k != "total") != counts["total"]:
        errors.append(f"{status.name}: total={counts['total']} не равен сумме модулей")
    return counts, errors


def surefire_count(module_dir: Path) -> int | None:
    reports = module_dir / "target" / "surefire-reports"
    if not reports.is_dir():
        return None
    total = 0
    for report in reports.glob("*.txt"):
        for line in report.read_text(encoding="utf-8", errors="replace").splitlines():
            m = re.search(r"Tests run:\s*(\d+)", line)
            if m:
                total += int(m.group(1))
                break
    return total


def check_counts(root: Path) -> list[str]:
    status = root / "docs" / "engine" / "status.md"
    if not status.is_file():
        return ["docs/engine/status.md отсутствует"]
    counts, errors = parse_counts(status)
    if not counts:
        return errors
    total = counts.get("total")
    readme = root / "README.md"
    if readme.is_file() and total is not None:
        if str(total) not in readme.read_text(encoding="utf-8"):
            errors.append(f"README.md: не содержит итоговое число тестов {total}")
    for module, expected in counts.items():
        if module in ("total", "game"):
            continue
        actual = surefire_count(root / module)
        if actual is not None and actual != expected:
            errors.append(
                f"{module}: status.md ожидает {expected}, surefire даёт {actual}; "
                "обновите docs/engine/status.md и README"
            )
    if not any((root / m / "target" / "surefire-reports").is_dir()
               for m in ("engine-common", "engine-ui", "engine-world", "engine-graphics", "engine")):
        print("check-docs: отчёты surefire не найдены, проверено только согласование README/status.md")
    return errors


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    files = markdown_files(root)
    errors = []
    errors.extend(check_links(root, files))
    errors.extend(check_legacy(root))
    errors.extend(check_counts(root))
    if errors:
        print("check-docs: FAILED")
        for error in errors:
            print(" - " + error)
        return 1
    print(f"check-docs: OK ({len(files)} markdown-файлов, ссылки и счётчики согласованы)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
