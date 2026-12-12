package com.enterprise.aiops.verifier.service;

import com.enterprise.aiops.contracts.build.CompilerDiagnostic;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class DotnetOutputParser {

    private static final Pattern MSBUILD_ERROR_PATTERN = Pattern.compile(
        "^\\s*(.+?)\\((\\d+),(\\d+)\\):\\s*error\\s+([A-Z0-9]+:\\s*.+?)(?:\\s*\\[.+\\])?$"
    );

    public List<CompilerDiagnostic> parseCompilerErrors(List<String> outputLines) {
        List<CompilerDiagnostic> diagnostics = new ArrayList<>();
        for (String line : outputLines) {
            Matcher matcher = MSBUILD_ERROR_PATTERN.matcher(line);
            if (matcher.matches()) {
                diagnostics.add(new CompilerDiagnostic(
                    matcher.group(1).trim(),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)),
                    matcher.group(4).trim()
                ));
            }
        }
        return diagnostics;
    }
}