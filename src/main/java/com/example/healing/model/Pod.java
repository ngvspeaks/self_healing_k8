package com.example.healing.model;

public record Pod(
    String name, 
    String namespace, 
    String memoryLimit, 
    String cpuLimit, 
    String status, 
    int crashCount
) {
    public Pod(String name, String namespace, String memoryLimit, String cpuLimit) {
        this(name, namespace, memoryLimit, cpuLimit, "Healthy", 0);
    }
}
