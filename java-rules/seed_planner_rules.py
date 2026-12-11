#!/usr/bin/env python3
"""
Seeds Java record / DTO NullPointerException refactoring rules (PLAN-12..15) and
optional open-source Semgrep/OpenRewrite YAML rules into public.planner_rule_catalog.
"""

import argparse
import glob
import os
from pathlib import Path
import yaml
import psycopg

DEFAULT_DSN = "postgresql://metrics_admin:metrics_pass@localhost:5433/microservice_metrics"

CUSTOM_NPE_RULES = [
    {
        "rule_code": "PLAN-12",
        "stack_tag": "java-records",
        "priority": 42,
        "source": "SEED",
        "rule_text": (
            "When a NullPointerException or helper method refactor involves a Java record or DTO, "
            "DO NOT pass the entire record/DTO object into helper/utility methods if the helper only "
            "reads a subset of fields. Narrow the helper method signature to accept ONLY the individual "
            "component types actually dereferenced inside the helper, and explicitly document the exact "
            "narrowed method signature in BOTH the helper and caller `instructions`."
        ),
    },
    {
        "rule_code": "PLAN-13",
        "stack_tag": "null-safety",
        "priority": 45,
        "source": "SEED",
        "rule_text": (
            "All null-checking for Java record/DTO components MUST happen at the CALLER site before "
            "invoking a narrowed helper method. Extract the required record fields at the caller, "
            "validate presence explicitly (e.g., `Objects.requireNonNull`, early return, or safe default "
            "per domain context), and never pass unvalidated nullable record fields downstream."
        ),
    },
    {
        "rule_code": "PLAN-14",
        "stack_tag": "java-spring",
        "priority": 48,
        "source": "SEED",
        "rule_text": (
            "Whenever a helper method signature is narrowed from a Java record to individual parameters, "
            "inspect the entire repository for ALL call sites invoking that helper method and include "
            "every affected caller file in Step 1 `steps[].targets` (`\"gate\": \"compile\"`) so zero "
            "broken call sites remain."
        ),
    },
    {
        "rule_code": "PLAN-15",
        "stack_tag": "testing",
        "priority": 65,
        "source": "SEED",
        "rule_text": (
            "In Step 2 (`\"gate\": \"test\"`), write JUnit 5 tests for the caller class that instantiate "
            "the Java record/DTO with `null` component values (reproducing the production stack trace) "
            "and assert that the caller handles the null record field safely without throwing "
            "`NullPointerException`, alongside a happy-path test with populated record fields."
        ),
    },
]


def parse_semgrep_yaml(yaml_dir: str, start_priority: int = 120) -> list[dict]:
    """Converts Semgrep/OpenRewrite YAML rules into concise planner_rule_catalog directives."""
    parsed = []
    if not yaml_dir or not os.path.isdir(yaml_dir):
        return parsed

    files = glob.glob(os.path.join(yaml_dir, "**", "*.y*ml"), recursive=True)
    priority = start_priority

    for filepath in sorted(files):
        with open(filepath, "r", encoding="utf-8") as f:
            docs = list(yaml.safe_load_all(f))

        for doc in docs:
            if not isinstance(doc, dict) or "rules" not in doc:
                continue
            for rule in doc["rules"]:
                raw_id = str(rule.get("id", Path(filepath).stem)).strip()
                message = " ".join(str(rule.get("message", "")).split())
                fix = " ".join(str(rule.get("fix", "")).split())
                if not message:
                    continue

                rule_code = f"OSS-{raw_id}"[:64]
                rule_text = f"[{raw_id}] {message}"
                if fix:
                    rule_text += f" Preferred fix pattern: {fix}"

                parsed.append({
                    "rule_code": rule_code,
                    "stack_tag": "java-spring",
                    "priority": priority,
                    "source": "OSS_IMPORT",
                    "rule_text": rule_text,
                })
                priority += 1
    return parsed


UPSERT_SQL = """
INSERT INTO public.planner_rule_catalog (
    rule_code,
    stack_tag,
    priority,
    rule_text,
    source,
    observation_count,
    enabled,
    updated_at
)
VALUES (
    %(rule_code)s,
    %(stack_tag)s,
    %(priority)s,
    %(rule_text)s,
    %(source)s,
    1,
    TRUE,
    NOW()
)
ON CONFLICT (rule_code) DO UPDATE SET
    stack_tag  = EXCLUDED.stack_tag,
    priority   = EXCLUDED.priority,
    rule_text  = EXCLUDED.rule_text,
    source     = EXCLUDED.source,
    enabled    = TRUE,
    updated_at = NOW();
"""


def main():
    parser = argparse.ArgumentParser(description="Seed public.planner_rule_catalog")
    parser.add_argument("--dsn", default=DEFAULT_DSN, help="PostgreSQL DSN")
    parser.add_argument("--yaml-dir", default="", help="Optional Semgrep/OpenRewrite YAML folder")
    parser.add_argument("--clean-empty", action="store_true", help="Remove blank AUTO_LEARNED rows")
    args = parser.parse_args()

    rules = list(CUSTOM_NPE_RULES)
    if args.yaml_dir:
        oss_rules = parse_semgrep_yaml(args.yaml_dir)
        print(f"Loaded {len(oss_rules)} OSS rules from {args.yaml_dir}")
        rules.extend(oss_rules)

    with psycopg.connect(args.dsn) as conn:
        with conn.cursor() as cur:
            if args.clean_empty:
                cur.execute("DELETE FROM public.planner_rule_catalog WHERE btrim(rule_text) = '';")
                print(f"Cleaned {cur.rowcount} empty rule row(s).")

            for r in rules:
                cur.execute(UPSERT_SQL, r)
        conn.commit()

    print(f"Upserted {len(rules)} rules into public.planner_rule_catalog.")


if __name__ == "__main__":
    main()
