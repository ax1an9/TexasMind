#!/usr/bin/env python3
"""Static architecture & boundary checks for TexasMind."""

from __future__ import annotations

from pathlib import Path
import sys

REPO_ROOT = Path(__file__).resolve().parents[1]

FORBIDDEN_CORE_IMPORTS = (
    "import org.springframework.",
    "import io.grpc.",
    "import com.fasterxml.jackson.",
    "import org.springframework.data.mongodb.",
)


def check_single_proto_source(errors: list[str]) -> None:
    protos = [
        p.relative_to(REPO_ROOT).as_posix()
        for p in REPO_ROOT.rglob("*.proto")
        if "target" not in p.parts and ".venv" not in p.parts and "node_modules" not in p.parts
    ]
    expected = ["poker-common/src/main/proto/poker_agent.proto"]
    if protos != expected:
        errors.append(f"Expected single .proto source {expected}, found: {protos}")


def check_poker_core_zero_framework(errors: list[str]) -> None:
    core_src = REPO_ROOT / "poker-core" / "src" / "main" / "java"
    for java_file in core_src.rglob("*.java"):
        text = java_file.read_text(encoding="utf-8")
        for forbidden in FORBIDDEN_CORE_IMPORTS:
            if forbidden in text:
                rel = java_file.relative_to(REPO_ROOT).as_posix()
                errors.append(f"poker-core must stay framework-free: {rel} contains '{forbidden}'")


def check_docs_and_adr_links(errors: list[str]) -> None:
    for required in ("AGENTS.md", "docs/adr/README.md"):
        if not (REPO_ROOT / required).exists():
            errors.append(f"Missing required governance file: {required}")


def main() -> int:
    errors: list[str] = []
    check_single_proto_source(errors)
    check_poker_core_zero_framework(errors)
    check_docs_and_adr_links(errors)

    if errors:
        print("Boundary check FAILED:")
        for err in errors:
            print(f"  - {err}")
        return 1

    print("Boundary check OK (single proto source, framework-free poker-core, AGENTS/ADR present).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
