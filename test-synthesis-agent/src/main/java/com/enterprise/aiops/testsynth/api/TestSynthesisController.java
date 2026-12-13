package com.enterprise.aiops.testsynth.api;

import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisRequest;
import com.enterprise.aiops.testsynth.model.TestSynthesisModels.TestSynthesisResponse;
import com.enterprise.aiops.testsynth.service.TestSynthesisOrchestrator;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/tests")
public class TestSynthesisController {

    private final TestSynthesisOrchestrator orchestrator;

    public TestSynthesisController(TestSynthesisOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
    }

    @PostMapping("/synthesize")
    @PreAuthorize("hasAnyRole('aiops-operator', 'aiops-admin')")
    public ResponseEntity<TestSynthesisResponse> synthesize(
            @RequestBody TestSynthesisRequest request,
            @AuthenticationPrincipal Jwt jwt) throws IOException {

        String bearerToken = (jwt != null) ? jwt.getTokenValue() : null;
        TestSynthesisResponse response = orchestrator.synthesizeTests(request, bearerToken);
        return ResponseEntity.ok(response);
    }
}
