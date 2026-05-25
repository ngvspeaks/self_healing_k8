package com.example.healing.model;

public record HealingResponse(
    String diagnosis,
    String recommendedMemory,
    String recommendedCpu,
    String patchYaml,
    boolean requiresHumanEscalation
) {}
