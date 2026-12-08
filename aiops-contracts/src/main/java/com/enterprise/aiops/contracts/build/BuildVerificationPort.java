// BuildVerificationPort.java
package com.enterprise.aiops.contracts.build;

public interface BuildVerificationPort {
    BuildVerificationResult verify(BuildVerificationRequest request);
}
