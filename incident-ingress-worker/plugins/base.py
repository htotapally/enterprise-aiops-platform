from abc import ABC, abstractmethod

class LanguagePlugin(ABC):
    language: str = ""

    @abstractmethod
    def can_handle(self, stack_trace: str) -> bool:
        """Return True if stack_trace matches this language when 'language' isn't explicitly passed."""

    @abstractmethod
    def parse_frames(self, lines: list[str]) -> tuple[str, str]:
        """Return (top_frame_signature, relative_target_source_path)."""

    @abstractmethod
    def build_goal(self, stack_trace: str) -> str:
        """Return the remediation prompt directive for this language."""
