// TestFailureDetail.java
package com.enterprise.aiops.contracts.build;

public record TestFailureDetail(
    String testClass,
    String testMethod,
    String failureType,           // e.g., "java.lang.AssertionError" or "ArchUnitRuleViolation"
    String message,
    String stackTraceSnippet
) {}
