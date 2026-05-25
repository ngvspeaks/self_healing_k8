package com.example.healing.model;

import java.time.Instant;

public record CrashEvent(
    String podName, 
    String namespace, 
    String reason, 
    String logSnippet, 
    Instant timestamp
) {
    public CrashEvent(String podName, String namespace, String reason, String logSnippet) {
        this(podName, namespace, reason, logSnippet, Instant.now());
    }
}
