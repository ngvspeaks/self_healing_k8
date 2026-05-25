package com.example.healing.controller;

import com.example.healing.service.SelfHealingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class AgentController {

    private final SelfHealingService healingService;

    @Autowired
    public AgentController(SelfHealingService healingService) {
        this.healingService = healingService;
    }

    @GetMapping("/state")
    public Map<String, Object> getState() {
        return healingService.getSimulationState();
    }

    @PostMapping("/reset")
    public Map<String, Object> reset() {
        healingService.resetSimulation();
        return healingService.getSimulationState();
    }

    @PostMapping("/crash")
    public Map<String, Object> simulateCrash(
            @RequestParam String podName,
            @RequestParam String reason,
            @RequestParam String logSnippet,
            @RequestHeader(value = "X-Gemini-Api-Key", required = false) String customApiKey
    ) {
        return healingService.processCrash(podName, reason, logSnippet, customApiKey);
    }
}
