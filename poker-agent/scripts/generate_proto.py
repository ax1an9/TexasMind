from __future__ import annotations

from pathlib import Path
import subprocess
import sys


AGENT_ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = AGENT_ROOT.parent
CANDIDATE_PROTOS = [
    REPO_ROOT / "poker-common" / "src" / "main" / "proto" / "poker_agent.proto",
    AGENT_ROOT / "proto" / "poker_agent.proto",
]
OUT = AGENT_ROOT / "src" / "poker_agent" / "grpc" / "generated"


def resolve_proto() -> Path:
    for candidate in CANDIDATE_PROTOS:
        if candidate.exists():
            return candidate
    raise FileNotFoundError(
        "Could not locate poker_agent.proto in any expected location: "
        + ", ".join(str(p) for p in CANDIDATE_PROTOS)
    )


def main() -> int:
    proto = resolve_proto()
    OUT.mkdir(parents=True, exist_ok=True)
    try:
        from grpc_tools import protoc  # type: ignore
    except ImportError:
        command = [
            sys.executable,
            "-m",
            "grpc_tools.protoc",
            f"-I{proto.parent}",
            f"--python_out={OUT}",
            f"--grpc_python_out={OUT}",
            str(proto),
        ]
        result = subprocess.call(command)
        if result == 0:
            _rewrite_generated_imports()
        return result

    args = [
        "grpc_tools.protoc",
        f"-I{proto.parent}",
        f"--python_out={OUT}",
        f"--grpc_python_out={OUT}",
        str(proto),
    ]
    result = protoc.main(args)
    if result == 0:
        _rewrite_generated_imports()
    return result


def _rewrite_generated_imports() -> None:
    grpc_file = OUT / "poker_agent_pb2_grpc.py"
    if not grpc_file.exists():
        return

    content = grpc_file.read_text(encoding="utf-8")
    content = content.replace(
        "import poker_agent_pb2 as poker__agent__pb2",
        "from . import poker_agent_pb2 as poker__agent__pb2",
    )
    grpc_file.write_text(content, encoding="utf-8")


if __name__ == "__main__":
    raise SystemExit(main())
