package com.enterprise.aiops.orchestrator.config;

import java.util.Map;

public record AgentRegistry(
        WorkspaceMapping workspaceMapping,
        Map<String, AgentDescriptor> agents
) {
    public record WorkspaceMapping(String verifierRootPrefix, String repoRootPrefix) {}

    public record AgentDescriptor(
            String protocol,
            String baseUrl,
            String endpoint,
            String observationsPath,
            String toolName
    ) {
        public String normalizedBaseUrl() {
            return baseUrl.replaceAll("/+$", "");
        }

        public String resolvedUrl(String fallbackPath) {
            String path = (endpoint != null && !endpoint.isBlank()) ? endpoint : fallbackPath;
            return normalizedBaseUrl() + path;
        }
    }

    public AgentDescriptor requireAgent(String key) {
        AgentDescriptor descriptor = (agents != null) ? agents.get(key) : null;
        if (descriptor == null) {
            throw new IllegalStateException("Missing required agent '" + key + "' in agent-registry.json");
        }
        return descriptor;
    }
}
