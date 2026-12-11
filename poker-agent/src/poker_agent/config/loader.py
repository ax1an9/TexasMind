from __future__ import annotations

import os
from pathlib import Path
import re

import yaml

from .schema import AgentConfig

_UNEXPANDED_VAR_RE = re.compile(r"^\$\{[A-Za-z_][A-Za-z0-9_]*\}$")


def _expand_env_values(value: object) -> object:
    if isinstance(value, str):
        expanded = os.path.expandvars(value).strip()
        if not expanded or _UNEXPANDED_VAR_RE.match(expanded):
            return None
        return expanded
    if isinstance(value, list):
        return [_expand_env_values(item) for item in value]
    if isinstance(value, dict):
        return {key: _expand_env_values(item) for key, item in value.items()}
    return value


def _apply_env_overrides(raw: dict) -> dict:
    llm = raw.setdefault("llm", {})
    if not isinstance(llm, dict):
        return raw

    env_map = {
        "LLM_PROVIDER": "provider",
        "LLM_MODEL": "model",
        "LLM_API_KEY": "api_key",
        "LLM_BASE_URL": "base_url",
    }
    for env_key, field in env_map.items():
        val = os.environ.get(env_key)
        if val is not None and val.strip():
            llm[field] = val.strip()
    return raw


def load_config(path: str | Path) -> AgentConfig:
    config_path = Path(path)
    raw = yaml.safe_load(config_path.read_text(encoding="utf-8"))
    if raw is None:
        raw = {}
    expanded = _expand_env_values(raw)
    if isinstance(expanded, dict):
        expanded = _apply_env_overrides(expanded)
    return AgentConfig.model_validate(expanded)
