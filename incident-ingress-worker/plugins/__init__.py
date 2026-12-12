import importlib
import pkgutil
from .base import LanguagePlugin

REGISTRY: dict[str, LanguagePlugin] = {}

for _, module_name, _ in pkgutil.iter_modules(__path__):
    if module_name == "base":
        continue
    module = importlib.import_module(f"{__name__}.{module_name}")
    for attr in vars(module).values():
        if isinstance(attr, type) and issubclass(attr, LanguagePlugin) and attr is not LanguagePlugin:
            instance = attr()
            REGISTRY[instance.language.lower()] = instance

def resolve_plugin(event: dict, stack_trace: str) -> LanguagePlugin:
    explicit = (event.get("language") or "").strip().lower()
    if explicit in REGISTRY:
        return REGISTRY[explicit]
    for plugin in REGISTRY.values():
        if plugin.can_handle(stack_trace):
            return plugin
    return next(iter(REGISTRY.values()))
