from __future__ import annotations

from abc import ABC, abstractmethod
from importlib import import_module
from typing import Type

from pydantic import BaseModel


class PokerTool(ABC):
    @property
    @abstractmethod
    def name(self) -> str:
        raise NotImplementedError

    @property
    @abstractmethod
    def description(self) -> str:
        raise NotImplementedError

    @property
    def args_schema(self) -> Type[BaseModel] | None:
        return None

    @abstractmethod
    def run(self, **kwargs: object) -> str:
        raise NotImplementedError

    def to_langchain_tool(self):
        try:
            module = import_module("langchain_core.tools")
            structured_tool = getattr(module, "StructuredTool")
        except ImportError as exc:  # pragma: no cover - optional runtime dependency
            raise RuntimeError("langchain-core is required to build LangChain tools") from exc

        kwargs = dict(
            name=self.name,
            description=self.description,
            func=self.run,
        )
        if self.args_schema is not None:
            kwargs["args_schema"] = self.args_schema
        return structured_tool.from_function(**kwargs)
