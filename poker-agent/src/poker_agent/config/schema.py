from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field


class LLMConfig(BaseModel):
    provider: Literal["openai", "anthropic", "ollama", "custom"] = "openai"
    model: str = "gpt-4o-mini"
    api_key: str | None = None
    base_url: str | None = None
    temperature: float = 0.7
    max_tokens: int = 1000


class ToolConfig(BaseModel):
    enabled: bool = True


class AgentConfig(BaseModel):
    name: str = "ProPokerAgent"
    mode: Literal["player", "advisor"] = "player"
    llm: LLMConfig = Field(default_factory=LLMConfig)
    tools: dict[str, ToolConfig] = Field(default_factory=dict)
    timeout_ms: int = 10000

    def is_tool_enabled(self, tool_name: str) -> bool:
        tool = self.tools.get(tool_name)
        return bool(tool and tool.enabled)
