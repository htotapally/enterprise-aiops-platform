package com.enterprise.aiops.verifier.service;

import com.enterprise.aiops.contracts.build.CompilerDiagnostic;
import com.enterprise.aiops.contracts.build.TestFailureDetail;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Component
public class MavenOutputParser {

    // Matches Maven compiler output: [ERROR] /path/to/File.java:[42,15] cannot find symbol
    private static final Pattern COMPILER_ERROR_PATTERN =
        Pattern.compile("^\\[ERROR]\\s+(.+\\.java):\\[(\\d+),(\\d+)]\\s+(.+)$");

    public List<CompilerDiagnostic> parseCompilerErrors(List<String> outputLines) {
        List<CompilerDiagnostic> diagnostics = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();

        for (int i = 0; i < outputLines.size(); i++) {
            String trimmed = outputLines.get(i).trim();
            Matcher matcher = COMPILER_ERROR_PATTERN.matcher(trimmed);
            if (matcher.matches()) {
                String file = matcher.group(1);
                int lineNum = Integer.parseInt(matcher.group(2));
                int colNum = Integer.parseInt(matcher.group(3));
                StringBuilder message = new StringBuilder(matcher.group(4));

                // Append indented javac detail lines (e.g., "symbol: class Foo", "location: class Bar")
                int j = i + 1;
                while (j < outputLines.size()) {
                    String nextRaw = outputLines.get(j);
                    String nextTrimmed = nextRaw.startsWith("[ERROR]")
                        ? nextRaw.substring("[ERROR]".length()).trim()
                        : nextRaw.trim();
                    if (nextTrimmed.startsWith("symbol:")
                        || nextTrimmed.startsWith("location:")
                        || nextTrimmed.startsWith("reason:")) {
                        message.append(" | ").append(nextTrimmed);
                        j++;
                    } else {
                        break;
                    }
                }
                i = j - 1;

                String key = file + ":" + lineNum + ":" + colNum + ":" + message;
                if (seen.add(key)) {
                    diagnostics.add(new CompilerDiagnostic(file, lineNum, colNum, message.toString()));
                }
            }
        }
        return diagnostics;
    }


    public List<TestFailureDetail> parseSurefireReports(Path workspaceDir) {
        Path surefireDir = workspaceDir.resolve("target/surefire-reports");
        if (!Files.isDirectory(surefireDir)) {
            return List.of();
        }

        List<TestFailureDetail> failures = new ArrayList<>();
        try (Stream<Path> files = Files.list(surefireDir)) {
            files.filter(p -> p.getFileName().toString().startsWith("TEST-")
                           && p.getFileName().toString().endsWith(".xml"))
                 .forEach(xmlFile -> failures.addAll(parseSingleReport(xmlFile)));
        } catch (IOException e) {
            failures.add(new TestFailureDetail(
                "SurefireReportParser",
                "parseSurefireReports",
                e.getClass().getSimpleName(),
                "Failed to read surefire reports: " + e.getMessage(),
                ""
            ));
        }
        return failures;
    }

    private List<TestFailureDetail> parseSingleReport(Path xmlFile) {
        List<TestFailureDetail> results = new ArrayList<>();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org", true);

            Document doc = factory.newDocumentBuilder().parse(xmlFile.toFile());
            NodeList testCases = doc.getElementsByTagName("testcase");

            for (int i = 0; i < testCases.getLength(); i++) {
                Element testCase = (Element) testCases.item(i);
                String className = testCase.getAttribute("classname");
                String methodName = testCase.getAttribute("name");

                extractFailureNode(testCase, "failure", className, methodName, results);
                extractFailureNode(testCase, "error", className, methodName, results);
            }
        } catch (Exception ignored) {
            // Skip malformed XML report
        }
        return results;
    }

    private void extractFailureNode(
            Element testCase,
            String tagName,
            String className,
            String methodName,
            List<TestFailureDetail> results) {
        NodeList nodes = testCase.getElementsByTagName(tagName);
        for (int i = 0; i < nodes.getLength(); i++) {
            Element failure = (Element) nodes.item(i);
            String type = failure.getAttribute("type");
            String message = failure.getAttribute("message");
            String body = failure.getTextContent() == null ? "" : failure.getTextContent().trim();

            if (message.contains("Architecture Violation") || body.contains("Architecture Violation")) {
                type = "ArchUnitRuleViolation";
            }

            String snippet = body.length() > 800 ? body.substring(0, 800) + "..." : body;
            results.add(new TestFailureDetail(className, methodName, type, message, snippet));
        }
    }
}
