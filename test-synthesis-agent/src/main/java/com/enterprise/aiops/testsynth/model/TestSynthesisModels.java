package com.enterprise.aiops.testsynth.model;

import java.util.List;
import java.util.Map;

public final class TestSynthesisModels {

    private TestSynthesisModels() {}

    public record TestSynthesisRequest(
            String serviceName,
            String targetClassPath,
            String repoRootOverride,
            String profile,
            boolean dryRun,
            boolean runVerification
    ) {
        public TestSynthesisRequest {
            profile = (profile == null || profile.isBlank()) ? "java-test-synthesis" : profile.trim();
        }
    }

    public record GeneratedTestFile(
            String tier,
            String relativePath,
            String content
    ) {}

    public record TestSynthesisResponse(
            String status,
            String serviceName,
            String targetClass,
            List<String> detectedInfrastructure,
            List<GeneratedTestFile> generatedFiles,
            Map<String, Object> verificationResult
    ) {}
}
