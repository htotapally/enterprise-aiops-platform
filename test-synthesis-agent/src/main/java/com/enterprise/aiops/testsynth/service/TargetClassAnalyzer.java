package com.enterprise.aiops.testsynth.service;

import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint;
import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint.ConstructorSignature;
import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint.InfrastructureDependency;
import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint.MethodSignature;
import com.enterprise.aiops.testsynth.model.ClassAnalysisBlueprint.ParameterInfo;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import com.github.javaparser.ast.expr.AnnotationExpr;

@Service
public class TargetClassAnalyzer {

    private static final Map<String, InfrastructureDependency> INFRASTRUCTURE_TYPE_RULES = Map.ofEntries(
            Map.entry("jdbctemplate", InfrastructureDependency.JDBC_DATABASE),
            Map.entry("namedparameterjdbctemplate", InfrastructureDependency.JDBC_DATABASE),
            Map.entry("datasource", InfrastructureDependency.JDBC_DATABASE),
            Map.entry("entitymanager", InfrastructureDependency.JDBC_DATABASE),
            Map.entry("kafkatemplate", InfrastructureDependency.KAFKA_MESSAGING),
            Map.entry("kafkaproducer", InfrastructureDependency.KAFKA_MESSAGING),
            Map.entry("restclient", InfrastructureDependency.HTTP_REST_CLIENT),
            Map.entry("resttemplate", InfrastructureDependency.HTTP_REST_CLIENT),
            Map.entry("webclient", InfrastructureDependency.HTTP_REST_CLIENT),
            Map.entry("properties", InfrastructureDependency.CONFIGURATION_PROPERTIES)
    );

    private final JavaParser javaParser;

    public TargetClassAnalyzer() {
        ParserConfiguration config = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21);
        this.javaParser = new JavaParser(config);
    }

    public ClassAnalysisBlueprint analyzeFile(Path sourceFilePath, String repoRelativePath) throws IOException {
        String sourceCode = Files.readString(sourceFilePath);
        return analyzeSource(sourceCode, repoRelativePath);
    }

    public ClassAnalysisBlueprint analyzeSource(String sourceCode, String repoRelativePath) {
        ParseResult<CompilationUnit> parseResult = javaParser.parse(sourceCode);
        CompilationUnit cu = parseResult.getResult()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Failed to parse Java source at " + repoRelativePath + ": " + parseResult.getProblems()));

        String packageName = cu.getPackageDeclaration()
                .map(pd -> pd.getName().asString())
                .orElse("");

        ClassOrInterfaceDeclaration targetClass = cu.findAll(ClassOrInterfaceDeclaration.class).stream()
                .filter(c -> !c.isInterface() && !c.isNestedType())
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No top-level class found in " + repoRelativePath));

        String className = targetClass.getNameAsString();
        String fqn = packageName.isEmpty() ? className : packageName + "." + className;
        String packagePath = packageName.replace('.', '/');
        String testDir = packagePath.isEmpty() ? "src/test/java" : "src/test/java/" + packagePath;

        List<String> annotations = targetClass.getAnnotations().stream()
                .map(AnnotationExpr::getNameAsString)
                .toList();


        List<ConstructorSignature> constructors = extractConstructors(targetClass);
        List<MethodSignature> methods = extractTestableMethods(targetClass);
        Set<InfrastructureDependency> infraDeps = classifyDependencies(constructors);

        List<String> recommendedTargets = List.of(
                testDir + "/Abstract" + className + "ContractTest.java",
                testDir + "/" + className + "PureMockTest.java",
                testDir + "/" + className + "StubTest.java",
                testDir + "/" + className + "IntegrationTest.java"
        );

        return new ClassAnalysisBlueprint(
                packageName,
                className,
                fqn,
                repoRelativePath,
                testDir,
                annotations,
                constructors,
                methods,
                infraDeps,
                recommendedTargets,
                sourceCode
        );
    }

    private List<ConstructorSignature> extractConstructors(ClassOrInterfaceDeclaration targetClass) {
        return targetClass.getConstructors().stream()
                .sorted(Comparator
                        .comparing((ConstructorDeclaration c) -> c.isAnnotationPresent("Autowired")).reversed()
                        .thenComparingInt(c -> c.getParameters().size()).reversed())
                .map(ctor -> new ConstructorSignature(
                        ctor.getAccessSpecifier().asString(),
                        ctor.isAnnotationPresent("Autowired"),
                        ctor.getParameters().stream()
                                .map(p -> new ParameterInfo(p.getType().asString(), p.getNameAsString()))
                                .toList()
                ))
                .toList();
    }

    private List<MethodSignature> extractTestableMethods(ClassOrInterfaceDeclaration targetClass) {
        return targetClass.getMethods().stream()
                .filter(m -> !m.isPrivate() && !m.isStatic() && !m.isAnnotationPresent("PostConstruct"))
                .map(m -> new MethodSignature(
                        m.getAccessSpecifier().asString(),
                        m.getType().asString(),
                        m.getNameAsString(),
                        m.getParameters().stream()
                                .map(p -> new ParameterInfo(p.getType().asString(), p.getNameAsString()))
                                .toList(),
                        m.getThrownExceptions().stream()
                                .map(Object::toString)
                                .toList()
                ))
                .toList();
    }

    private Set<InfrastructureDependency> classifyDependencies(List<ConstructorSignature> constructors) {
        Set<InfrastructureDependency> detected = EnumSet.noneOf(InfrastructureDependency.class);
        if (constructors.isEmpty()) {
            return detected;
        }

        // Inspect parameters of the primary constructor (first after sorting)
        for (ParameterInfo param : constructors.getFirst().parameters()) {
            String normalizedType = param.type().toLowerCase(Locale.ROOT);
            InfrastructureDependency matched = INFRASTRUCTURE_TYPE_RULES.entrySet().stream()
                    .filter(entry -> normalizedType.contains(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(InfrastructureDependency.COLLABORATOR_INTERFACES);
            detected.add(matched);
        }
        return detected;
    }
}
