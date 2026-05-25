package com.example.healing.model;

public record HealingAction(
    String podName, 
    String patchYaml, 
    String description
) {}
