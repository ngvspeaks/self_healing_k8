package com.example.healing.model;

import java.time.Instant;

public record EscalationTicket(
    String ticketId, 
    String podName, 
    String namespace, 
    int crashCount, 
    String reason, 
    String logSnippet, 
    Instant timestamp
) {}
