// incident-triage-agent/src/main/java/com/enterprise/aiops/planner/a2a/A2ATaskStore.java
package com.enterprise.aiops.planner.a2a;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class A2ATaskStore {

    private final Map<String, Map<String, Object>> tasks = new ConcurrentHashMap<>();

    public void putWorking(String taskId, String contextId) {
        tasks.put(taskId, Map.of(
                "id", taskId,
                "contextId", contextId,
                "status", Map.of(
                        "state", "TASK_STATE_WORKING",
                        "timestamp", Instant.now().toString()
                )
        ));
    }

    public void putCompleted(String taskId, String contextId, Object artifactData) {
        tasks.put(taskId, Map.of(
                "id", taskId,
                "contextId", contextId,
                "status", Map.of(
                        "state", "TASK_STATE_COMPLETED",
                        "timestamp", Instant.now().toString()
                ),
                "artifacts", List.of(
                        Map.of(
                                "artifactId", "art-" + taskId,
                                "name", "triage-plan-report",
                                "parts", List.of(Map.of("data", artifactData))
                        )
                )
        ));
    }

    public void putFailed(String taskId, String contextId, String errorMessage) {
        tasks.put(taskId, Map.of(
                "id", taskId,
                "contextId", contextId,
                "status", Map.of(
                        "state", "TASK_STATE_FAILED",
                        "message", errorMessage,
                        "timestamp", Instant.now().toString()
                )
        ));
    }

    public Map<String, Object> get(String taskId) {
        return tasks.get(taskId);
    }

    public Map<String, Object> asSendMessageResult(String taskId) {
        Map<String, Object> task = tasks.get(taskId);
        return task != null ? Map.of("task", task) : Map.of();
    }
}
