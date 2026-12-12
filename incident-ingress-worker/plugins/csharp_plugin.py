import re
from .base import LanguagePlugin

CSHARP_FRAME_REGEX = re.compile(
    r"at\s+([a-zA-Z0-9_.<>`$+]+)\(.*?\)\s+in\s+(?:.*?[/\\])?([a-zA-Z0-9_]+\.cs):line\s+(\d+)"
)

class CSharpPlugin(LanguagePlugin):
    language = "csharp"

    def can_handle(self, stack_trace: str) -> bool:
        return ".cs:line" in stack_trace or "System." in stack_trace or "Microsoft.AspNetCore" in stack_trace

    def parse_frames(self, lines: list[str]) -> tuple[str, str]:
        for line in lines[1:]:
            match = CSHARP_FRAME_REGEX.search(line)
            if match and not match.group(1).startswith(("System.", "Microsoft.")):
                method_sig, cs_file, line_no = match.groups()
                return f"{method_sig}:{line_no}", cs_file
        return "unknown_frame", ""

    def build_goal(self, stack_trace: str) -> str:
        directive = (
            "Remediate production .NET 10 / ASP.NET Core exception from the stack trace below. "
            "Apply minimal, defensive C# fixes (such as filtering for .AspNetCore. cookies and "
            "URL-encoding values with Uri.EscapeDataString, null guards, and safe DI registrations) "
            "without breaking existing Razor/Blazor or MCP endpoints, and ensure `dotnet build` passes cleanly."
        )
        return f"{directive}\n\nProduction Stack Trace:\n{stack_trace[:3500]}"
