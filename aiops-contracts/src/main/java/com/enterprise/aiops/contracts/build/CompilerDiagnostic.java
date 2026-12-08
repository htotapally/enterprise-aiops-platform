// CompilerDiagnostic.java
package com.enterprise.aiops.contracts.build;

public record CompilerDiagnostic(
    String filePath,
    int line,
    int column,
    String message
) {}
