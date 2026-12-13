package com.enterprise.aiops.testing;

import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Set;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(RunOnTestTier.TestTierCondition.class)
public @interface RunOnTestTier {

    TestTier value();

    class TestTierCondition implements ExecutionCondition {
        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return AnnotationSupport.findAnnotation(context.getElement(), RunOnTestTier.class)
                    .map(annotation -> {
                        TestTier required = annotation.value();
                        Set<TestTier> active = TestTier.resolveActiveTiers();
                        return active.contains(required)
                                ? ConditionEvaluationResult.enabled("TestTier '" + required.key() + "' is active")
                                : ConditionEvaluationResult.disabled("Skipping TestTier '" + required.key() + "' (active: " + active + ")");
                    })
                    .orElseGet(() -> ConditionEvaluationResult.enabled("No @RunOnTestTier restriction"));
        }
    }
}
