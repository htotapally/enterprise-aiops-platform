#!/usr/bin/env python3
"""
aiops-incident-ingress:
Consumes live exception events from Kafka (prod.app.exceptions), performs atomic SHA-256
stack-trace deduplication in PostgreSQL (public.triage_incidents), and dispatches novel
defects asynchronously as durable Temporal workflows on aiops-remediation-queue.
"""

import asyncio
import hashlib
import json
import os
import re
import time
import uuid
import psycopg
from confluent_kafka import Consumer
from temporalio.client import Client
from temporalio.common import WorkflowIDReusePolicy
from temporalio.exceptions import WorkflowAlreadyStartedError

KAFKA_BOOTSTRAP = os.getenv("KAFKA_BOOTSTRAP", "aiops-kafka:29092")
KAFKA_TOPIC = os.getenv("KAFKA_TOPIC", "prod.app.exceptions")
CONSUMER_GROUP = os.getenv("CONSUMER_GROUP", "aiops-incident-ingress-group")

PG_DSN = os.getenv(
    "PG_DSN",
    "postgresql://metrics_admin:metrics_pass@host.docker.internal:5433/microservice_metrics",
)
TEMPORAL_TARGET = os.getenv("TEMPORAL_TARGET", "aiops-temporal:7233")
TEMPORAL_NAMESPACE = os.getenv("TEMPORAL_NAMESPACE", "default")
TEMPORAL_TASK_QUEUE = os.getenv("TEMPORAL_TASK_QUEUE", "aiops-remediation-queue")
POLICY_PROFILE = os.getenv("POLICY_PROFILE", "strict-prod")

# JSON map of service_name -> repoDir expected by aiops-governance-coordinator
SERVICE_REPO_MAP = json.loads(
    os.getenv(
        "SERVICE_REPO_MAP",
        '{"spring-di-refactor-slice": "/repos/spring-di-refactor-slice"}',
    )
)

APP_FRAME_REGEX = re.compile(
    r"at\s+(com\.example\.[a-zA-Z0-9_.$]+)\(([a-zA-Z0-9_]+\.java):(\d+)\)"
)


def compute_fingerprint(service_name: str, stack_trace: str) -> tuple[str, str, str]:
    lines = [line.strip() for line in stack_trace.splitlines() if line.strip()]
    exception_header = lines[0] if lines else "UnknownException"
    exception_class = exception_header.split(":")[0].strip()

    top_frame = "unknown_frame"
    target_source = ""
    for line in lines[1:]:
        match = APP_FRAME_REGEX.search(line)
        if match:
            fqn_method, java_file, line_no = match.groups()
            top_frame = f"{fqn_method}:{line_no}"
            pkg_path = "/".join(fqn_method.split(".")[:-2])
            target_source = f"src/main/java/{pkg_path}/{java_file}"
            break

    raw_sig = f"{service_name}|{exception_class}|{top_frame}"
    fingerprint = hashlib.sha256(raw_sig.encode("utf-8")).hexdigest()[:32]
    return fingerprint, exception_header, target_source


def build_remediation_goal(stack_trace: str) -> str:
    if "NullPointerException" in stack_trace:
        directive = (
            "Remediate production NullPointerException from stack trace below. "
            "If a helper method accepts an entire Java record/DTO and dereferences a subset of fields, "
            "narrow the helper method signature to accept only the required individual parameters, "
            "perform explicit null-checking at all caller sites, and add JUnit 5 regression tests "
            "with null record components."
        )
    else:
        directive = (
            "Remediate production exception in the legacy Spring service below while satisfying all "
            "ArchUnit architectural rules and JUnit 5 tests. Replace raw DriverManager/field injection "
            "anti-patterns with constructor-injected Spring Data / JdbcTemplate or JdbcClient abstractions, "
            "eliminate System.out/printStackTrace, and add JUnit 5 unit tests."
        )
    return f"{directive}\n\nProduction Stack Trace:\n{stack_trace[:3500]}"
UPSERT_INCIDENT_SQL = """
INSERT INTO public.triage_incidents (
    fingerprint, incident_id, service_name, repo_dir, root_exception, target_source_path, status
)
VALUES (%s, %s, %s, %s, %s, %s, 'QUEUED')
ON CONFLICT (fingerprint) DO UPDATE SET
    occurrence_count = public.triage_incidents.occurrence_count + 1,
    last_seen_at = NOW()
RETURNING (xmax = 0) AS is_new_incident, incident_id, occurrence_count, status;
"""

UPDATE_STATUS_SQL = """
UPDATE public.triage_incidents
SET status = %s, last_seen_at = NOW()
WHERE fingerprint = %s;
"""


def set_incident_status(fingerprint: str, status: str) -> None:
    with psycopg.connect(PG_DSN) as conn:
        with conn.cursor() as cur:
            cur.execute(UPDATE_STATUS_SQL, (status, fingerprint))
        conn.commit()


async def connect_temporal_with_retry() -> Client:
    while True:
        try:
            print(
                f"[aiops-incident-ingress] Connecting to Temporal {TEMPORAL_TARGET} (ns={TEMPORAL_NAMESPACE})...",
                flush=True,
            )
            client = await Client.connect(TEMPORAL_TARGET, namespace=TEMPORAL_NAMESPACE)
            print("[aiops-incident-ingress] Connected to Temporal", flush=True)
            return client
        except Exception as err:
            print(f"[TEMPORAL RECONNECT] {err} — retrying in 3s...", flush=True)
            await asyncio.sleep(3)


async def dispatch_to_temporal(
    temporal_client: Client,
    fingerprint: str,
    incident_id: str,
    repo_dir: str,
    target_source: str,
    stack_trace: str,
) -> None:
    run_id = f"kafka-{incident_id}"
    workflow_id = f"remediation-{run_id}"
    trace_id = uuid.uuid4().hex  # 32-char W3C traceId for Langfuse correlation
    goal = build_remediation_goal(stack_trace)

    # Matches Java record com.enterprise.aiops.orchestrator.workflow.RemediationRequest
    request_payload = {
        "runId": run_id,
        "traceId": trace_id,
        "repoDir": repo_dir,
        "goal": goal,
        "targetSourcePath": target_source or None,
        "policyProfile": POLICY_PROFILE,
    }

    try:
        handle = await temporal_client.start_workflow(
            "RemediationWorkflow",
            request_payload,
            id=workflow_id,
            task_queue=TEMPORAL_TASK_QUEUE,
            id_reuse_policy=WorkflowIDReusePolicy.REJECT_DUPLICATE,
        )
        print(
            f"[TEMPORAL DISPATCHED] {incident_id} -> workflow_id={handle.id} run_id={handle.result_run_id} trace_id={trace_id}",
            flush=True,
        )
        set_incident_status(fingerprint, "DISPATCHED")
    except WorkflowAlreadyStartedError:
        print(
            f"[TEMPORAL ALREADY STARTED] {incident_id} -> workflow_id={workflow_id}",
            flush=True,
        )
    except Exception as ex:
        print(f"[TEMPORAL DISPATCH FAILED] {incident_id} -> {ex}", flush=True)
        set_incident_status(fingerprint, "FAILED")
        raise
async def run_worker() -> None:
    temporal_client = await connect_temporal_with_retry()

    print(f"[aiops-incident-ingress] Connecting to Kafka {KAFKA_BOOTSTRAP}...", flush=True)
    consumer = Consumer({
        "bootstrap.servers": KAFKA_BOOTSTRAP,
        "group.id": CONSUMER_GROUP,
        "auto.offset.reset": "latest",
        "enable.auto.commit": False,
    })
    consumer.subscribe([KAFKA_TOPIC])
    print(f"[aiops-incident-ingress] Subscribed to '{KAFKA_TOPIC}'", flush=True)

    while True:
        try:
            with psycopg.connect(PG_DSN) as conn:
                while True:
                    msg = consumer.poll(1.0)
                    if msg is None:
                        await asyncio.sleep(0.01)
                        continue
                    if msg.error():
                        print(f"[KAFKA ERROR] {msg.error()}", flush=True)
                        continue

                    try:
                        event = json.loads(msg.value().decode("utf-8"))
                    except Exception as parse_err:
                        print(f"[SKIP INVALID JSON] {parse_err}", flush=True)
                        consumer.commit(msg)
                        continue

                    service_name = event.get("service_name", "spring-di-refactor-slice")
                    stack_trace = event.get("stack_trace", "")
                    repo_dir = SERVICE_REPO_MAP.get(service_name)
                    if not repo_dir or not stack_trace:
                        consumer.commit(msg)
                        continue

                    fingerprint, exc_header, target_source = compute_fingerprint(
                        service_name, stack_trace
                    )
                    new_incident_id = f"INC-{uuid.uuid4().hex[:8]}"

                    with conn.cursor() as cur:
                        cur.execute(
                            UPSERT_INCIDENT_SQL,
                            (
                                fingerprint,
                                new_incident_id,
                                service_name,
                                repo_dir,
                                stack_trace[:4000],
                                target_source,
                            ),
                        )
                        is_new, incident_id, count, status = cur.fetchone()
                    conn.commit()

                    if is_new:
                        print(
                            f"[NEW INCIDENT] {incident_id} ({exc_header}) -> starting Temporal workflow",
                            flush=True,
                        )
                        await dispatch_to_temporal(
                            temporal_client,
                            fingerprint,
                            incident_id,
                            repo_dir,
                            target_source,
                            stack_trace,
                        )
                    else:
                        print(
                            f"[DEDUPED] {incident_id} | count={count} | status={status} | skipped",
                            flush=True,
                        )

                    consumer.commit(msg)
        except psycopg.OperationalError as db_err:
            print(f"[DB RECONNECT] {db_err} — retrying in 3s...", flush=True)
            await asyncio.sleep(3)


def main() -> None:
    asyncio.run(run_worker())


if __name__ == "__main__":
    main()
