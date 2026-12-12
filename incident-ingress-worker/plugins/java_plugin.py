import re
from .base import LanguagePlugin

JAVA_FRAME_REGEX = re.compile(
    r"at\s+(com\.example\.[a-zA-Z0-9_.$]+)\(([a-zA-Z0-9_]+\.java):(\d+)\)"
)

class JavaPlugin(LanguagePlugin):
    language = "java"

    def can_handle(self, stack_trace: str) -> bool:
        return ".java:" in stack_trace or "java.lang." in stack_trace

    def parse_frames(self, lines: list[str]) -> tuple[str, str]:
        for line in lines[1:]:
            match = JAVA_FRAME_REGEX.search(line)
            if match:
                fqn_method, java_file, line_no = match.groups()
                pkg_path = "/".join(fqn_method.split(".")[:-2])
                return f"{fqn_method}:{line_no}", f"src/main/java/{pkg_path}/{java_file}"
        return "unknown_frame", ""

    def build_goal(self, stack_trace: str) -> str:
        if "NullPointerException" in stack_trace:
            directive = (
                "Remediate production NullPointerException from stack trace below. "
                "Narrow helper method signatures to accept only required parameters, "
                "perform explicit null-checking at caller sites, and add JUnit 5 tests."
            )
        else:
            directive = (
                "Remediate production exception in the legacy Spring service below while satisfying all "
                "ArchUnit architectural rules and JUnit 5 tests."
            )
        return f"{directive}\n\nProduction Stack Trace:\n{stack_trace[:3500]}"
