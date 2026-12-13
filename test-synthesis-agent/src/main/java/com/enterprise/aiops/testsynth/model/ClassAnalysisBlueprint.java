package com.enterprise.aiops.testsynth.model;

import java.util.List;
import java.util.Set;

public record ClassAnalysisBlueprint(
        String packageName,
        String className,
        String fullyQualifiedName,
        String sourceFilePath,
        String testPackageDirectory,
        List<String> annotations,
        List<ConstructorSignature> constructors,
        List<MethodSignature> testableMethods,
        Set<InfrastructureDependency> detectedInfrastructure,
        List<String> recommendedTestTargets,
        String rawSourceCode
) {
    public record ParameterInfo(String type, String name) {}

    public record ConstructorSignature(
            String visibility,
            boolean autowired,
            List<ParameterInfo> parameters
    ) {}

    public record MethodSignature(
            String visibility,
            String returnType,
            String name,
            List<ParameterInfo> parameters,
            List<String> thrownExceptions
    ) {}

    public enum InfrastructureDependency {
        JDBC_DATABASE,
        KAFKA_MESSAGING,
        HTTP_REST_CLIENT,
        CONFIGURATION_PROPERTIES,
        COLLABORATOR_INTERFACES
    }
}
