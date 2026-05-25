package com.example.healing.service;

import com.example.healing.model.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.apis.AppsV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.util.Config;
import io.kubernetes.client.openapi.models.*;
import io.kubernetes.client.custom.V1Patch;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SelfHealingService {

    private final ChatClient defaultChatClient;
    private final ConcurrentHashMap<String, Pod> podRegistry = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> failureTracker = new ConcurrentHashMap<>();
    
    private final List<String> systemLogs = Collections.synchronizedList(new ArrayList<>());
    private final List<CrashEvent> crashEvents = Collections.synchronizedList(new ArrayList<>());
    private final List<HealingAction> healingActions = Collections.synchronizedList(new ArrayList<>());
    private final List<EscalationTicket> escalationTickets = Collections.synchronizedList(new ArrayList<>());

    @Value("${spring.ai.google.genai.api-key:}")
    private String configuredApiKey;

    @Value("${agent.mode:simulation}")
    private String agentMode;

    private ApiClient k8sClient;
    private CoreV1Api coreV1Api;
    private AppsV1Api appsV1Api;

    @Autowired
    public SelfHealingService(ChatClient.Builder chatClientBuilder, ChatModel chatModel) {
        this.defaultChatClient = chatClientBuilder
            .defaultSystem("""
                You are an expert Kubernetes Site Reliability Engineer (SRE).
                You analyze container crash logs, diagnose the root cause, and provide a self-healing action.
                Your response MUST follow the specified JSON schema.
                Ensure you provide:
                1. A brief explanation/diagnosis of what went wrong (under 'diagnosis').
                2. Recommended memory limit (under 'recommendedMemory') e.g. "2Gi" if it was OOM, or keep same.
                3. Recommended CPU limit (under 'recommendedCpu') e.g. "1000m" if CPU starvation, or keep same.
                4. A valid Kubernetes YAML deployment patch in 'patchYaml' field targeting the 'app' container resources.
                5. An escalation flag 'requiresHumanEscalation' set to true if the issue is a database credentials error (FileNotFound/AccessDenied) or config file missing, because code patches/resource limit modifications won't fix those.
                """)
            .build();
        
        initializeRegistry();
        logToSystem("Self-Healing Agent Service initialized. Cluster monitoring active.");
    }

    @jakarta.annotation.PostConstruct
    public void init() {
        if ("k8s".equalsIgnoreCase(agentMode)) {
            try {
                this.k8sClient = Config.defaultClient();
                io.kubernetes.client.openapi.Configuration.setDefaultApiClient(k8sClient);
                this.coreV1Api = new CoreV1Api();
                this.appsV1Api = new AppsV1Api();
                logToSystem("Successfully connected to local Kubernetes cluster.");
                syncWithK8sCluster();
                startK8sWatcher();
            } catch (Exception e) {
                logToSystem("WARN: Failed to connect to Kubernetes cluster: " + e.getMessage() + ". Defaulting to simulation mode.");
                this.agentMode = "simulation";
            }
        }
    }

    private void syncWithK8sCluster() {
        try {
            logToSystem("Synchronizing local state with Kubernetes cluster...");
            List<String[]> targetDeployments = List.of(
                new String[]{"web-frontend-7c9db4", "production"},
                new String[]{"payment-processor-85f", "production"},
                new String[]{"auth-service-2a", "security"}
            );

            for (String[] target : targetDeployments) {
                String name = target[0];
                String namespace = target[1];
                try {
                    V1Deployment dep = appsV1Api.readNamespacedDeployment(name, namespace).execute();
                    V1Container container = dep.getSpec().getTemplate().getSpec().getContainers().get(0);
                    Map<String, io.kubernetes.client.custom.Quantity> limits = container.getResources().getLimits();
                    
                    String memLimit = limits != null && limits.containsKey("memory") ? limits.get("memory").toSuffixedString() : "512Mi";
                    String cpuLimit = limits != null && limits.containsKey("cpu") ? limits.get("cpu").toSuffixedString() : "500m";
                    
                    String status = "Healthy";
                    int crashes = 0;
                    
                    V1PodList podList = coreV1Api.listNamespacedPod(namespace).labelSelector("app=" + name.split("-")[0]).execute();
                    if (podList.getItems() != null && !podList.getItems().isEmpty()) {
                        V1Pod firstPod = podList.getItems().get(0);
                        if (firstPod.getStatus().getContainerStatuses() != null && !firstPod.getStatus().getContainerStatuses().isEmpty()) {
                            var cStatus = firstPod.getStatus().getContainerStatuses().get(0);
                            crashes = cStatus.getRestartCount();
                            if (cStatus.getState().getWaiting() != null) {
                                status = cStatus.getState().getWaiting().getReason();
                            } else if (cStatus.getState().getTerminated() != null) {
                                status = cStatus.getState().getTerminated().getReason();
                            }
                        }
                    }
                    
                    registerPod(new Pod(name, namespace, memLimit, cpuLimit, status, crashes));
                    failureTracker.put(name, crashes);
                    logToSystem("Synced K8s Deployment " + name + " (Limits: RAM=" + memLimit + ", CPU=" + cpuLimit + ", Status=" + status + ", Crashes=" + crashes + ")");
                } catch (Exception e) {
                    logToSystem("Deployment " + name + " not found in namespace " + namespace + ". Registering simulation placeholder. Run 'kubectl apply -f deploy-mock-pods.yml' to deploy.");
                    registerPod(new Pod(name, namespace, "512Mi", "500m"));
                }
            }
        } catch (Exception e) {
            logToSystem("Error synchronizing K8s state: " + e.getMessage());
        }
    }

    private void startK8sWatcher() {
        Thread watcherThread = new Thread(() -> {
            logToSystem("K8s background watcher thread started.");
            while ("k8s".equalsIgnoreCase(agentMode)) {
                try {
                    Thread.sleep(5000);
                    
                    for (Pod pod : getPods()) {
                        try {
                            V1PodList podList = coreV1Api.listNamespacedPod(pod.namespace()).labelSelector("app=" + pod.name().split("-")[0]).execute();
                            
                            if (podList.getItems() != null && !podList.getItems().isEmpty()) {
                                V1Pod k8sPod = podList.getItems().get(0);
                                if (k8sPod.getStatus().getContainerStatuses() != null && !k8sPod.getStatus().getContainerStatuses().isEmpty()) {
                                    var cStatus = k8sPod.getStatus().getContainerStatuses().get(0);
                                    int currentCrashes = cStatus.getRestartCount();
                                    
                                    if (currentCrashes > pod.crashCount()) {
                                        logToSystem("K8s Watcher detected pod restart: " + pod.name() + " (" + currentCrashes + " restarts)");
                                        
                                        String logSnippet = "No logs retrieved.";
                                        try {
                                            logSnippet = coreV1Api.readNamespacedPodLog(
                                                k8sPod.getMetadata().getName(), 
                                                pod.namespace()
                                            ).execute();
                                        } catch (Exception logEx) {
                                            logSnippet = "Error reading logs: " + logEx.getMessage();
                                        }
                                        
                                        String reason = "Error";
                                        if (cStatus.getState().getTerminated() != null) {
                                            reason = cStatus.getState().getTerminated().getReason();
                                        } else if (cStatus.getLastState().getTerminated() != null) {
                                            reason = cStatus.getLastState().getTerminated().getReason();
                                        }
                                        
                                        processCrash(pod.name(), reason, logSnippet, null);
                                    }
                                }
                            }
                        } catch (Exception e) {
                            // Ignore pod specific exceptions
                        }
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    // Ignore watcher loop exceptions
                }
            }
        });
        watcherThread.setDaemon(true);
        watcherThread.start();
    }

    private void initializeRegistry() {
        podRegistry.clear();
        failureTracker.clear();
        crashEvents.clear();
        healingActions.clear();
        escalationTickets.clear();
        systemLogs.clear();

        registerPod(new Pod("web-frontend-7c9db4", "production", "512Mi", "500m"));
        registerPod(new Pod("payment-processor-85f", "production", "1Gi", "1000m"));
        registerPod(new Pod("auth-service-2a", "security", "256Mi", "200m"));
        
        logToSystem("Initial cluster topology registered: web-frontend-7c9db4 (512Mi), payment-processor-85f (1Gi), auth-service-2a (256Mi).");
    }

    public void registerPod(Pod pod) {
        podRegistry.put(pod.name(), pod);
    }

    public void resetSimulation() {
        initializeRegistry();
        if ("k8s".equalsIgnoreCase(agentMode)) {
            syncWithK8sCluster();
        }
    }

    public Collection<Pod> getPods() {
        return podRegistry.values();
    }

    public Map<String, Object> getSimulationState() {
        Map<String, Object> state = new HashMap<>();
        state.put("pods", getPods());
        state.put("crashEvents", new ArrayList<>(crashEvents));
        state.put("healingActions", new ArrayList<>(healingActions));
        state.put("escalationTickets", new ArrayList<>(escalationTickets));
        state.put("systemLogs", new ArrayList<>(systemLogs));
        
        boolean hasRealKey = configuredApiKey != null && !configuredApiKey.trim().isEmpty() && !configuredApiKey.startsWith("dummy");
        state.put("isRealAiEnabled", hasRealKey);
        
        return state;
    }

    public void logToSystem(String message) {
        String timestampedMessage = String.format("[%s] %s", Instant.now(), message);
        systemLogs.add(timestampedMessage);
        System.out.println(timestampedMessage);
    }

    public synchronized Map<String, Object> processCrash(String podName, String reason, String logSnippet, String customApiKey) {
        Pod pod = podRegistry.get(podName);
        if (pod == null) {
            logToSystem("WARN: Received crash event for unregistered pod: " + podName);
            return getSimulationState();
        }

        logToSystem("⚠️ CRASH DETECTED: Pod '" + podName + "' crashed in namespace '" + pod.namespace() + "' due to '" + reason + "'");
        
        CrashEvent event = new CrashEvent(podName, pod.namespace(), reason, logSnippet);
        crashEvents.add(event);

        // Atomic compute of failure counts
        int crashCount = failureTracker.compute(podName, (key, count) -> (count == null) ? 1 : count + 1);
        
        // Update pod crash count
        podRegistry.compute(podName, (key, currentPod) -> {
            if (currentPod == null) return null;
            return new Pod(currentPod.name(), currentPod.namespace(), currentPod.memoryLimit(), currentPod.cpuLimit(), "Crashing", crashCount);
        });

        // Determine if we should make a real AI call
        String activeKey = (customApiKey != null && !customApiKey.trim().isEmpty()) ? customApiKey : configuredApiKey;
        boolean isRealAiCall = activeKey != null && !activeKey.trim().isEmpty() && !activeKey.startsWith("dummy");

        HealingResponse aiResponse = null;

        if (isRealAiCall) {
            try {
                logToSystem("Initiating Spring AI diagnostics via Google Gemini...");
                ChatClient client = getChatClientForApiKey(activeKey);
                
                String prompt = String.format("""
                    Pod Name: %s
                    Namespace: %s
                    Reason: %s
                    Log Snippet: %s
                    Current CPU: %s
                    Current Memory: %s
                    Crash Count: %d
                    """, pod.name(), pod.namespace(), reason, logSnippet, pod.cpuLimit(), pod.memoryLimit(), crashCount);
                
                aiResponse = client.prompt()
                    .user(prompt)
                    .call()
                    .entity(HealingResponse.class);
                
                logToSystem("AI Diagnosis: " + aiResponse.diagnosis());
                logToSystem("AI Recommendation: Memory=" + aiResponse.recommendedMemory() + ", CPU=" + aiResponse.recommendedCpu());
            } catch (Exception e) {
                logToSystem("AI call failed: " + e.getMessage() + ". Falling back to rule-based diagnostics.");
                e.printStackTrace();
            }
        } else {
            logToSystem("AI not active (no key provided). Falling back to rule-based diagnostics.");
        }

        // Apply fallback rules if AI response wasn't generated
        if (aiResponse == null) {
            aiResponse = generateFallbackResponse(pod, event, crashCount);
        }

        // Enforce threshold rules (3rd crash automatically escalates, or if flag is set)
        boolean requiresHumanEscalation = aiResponse.requiresHumanEscalation() || (crashCount >= 3);

        if (requiresHumanEscalation) {
            // Suspends auto-healing, escalate to human
            String ticketId = "ESC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            EscalationTicket ticket = new EscalationTicket(
                ticketId,
                podName,
                pod.namespace(),
                crashCount,
                reason,
                logSnippet,
                Instant.now()
            );
            escalationTickets.add(ticket);
            
            // Update pod status to Escalated
            podRegistry.compute(podName, (key, currentPod) -> {
                if (currentPod == null) return null;
                return new Pod(currentPod.name(), currentPod.namespace(), currentPod.memoryLimit(), currentPod.cpuLimit(), "Escalated", crashCount);
            });

            logToSystem("🚨 CRITICAL: Threshold breached or configuration error. Created Escalation Ticket " + ticketId + ". Auto-healing suspended.");
        } else {
            // Apply healing action patch
            final String targetMemory = aiResponse.recommendedMemory();
            final String targetCpu = aiResponse.recommendedCpu();
            
            HealingAction action = new HealingAction(podName, aiResponse.patchYaml(), aiResponse.diagnosis());
            healingActions.add(action);

            // Apply patch to Kubernetes if in k8s mode
            if ("k8s".equalsIgnoreCase(agentMode)) {
                try {
                    logToSystem("Applying live strategic merge patch to deployment: " + podName);
                    String jsonPatch = String.format("""
                        {
                          "spec": {
                            "template": {
                              "spec": {
                                "containers": [
                                  {
                                    "name": "app",
                                    "resources": {
                                      "limits": {
                                        "memory": "%s",
                                        "cpu": "%s"
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          }
                        }
                        """, targetMemory, targetCpu);
                    
                    V1Patch patch = new V1Patch(jsonPatch);
                    io.kubernetes.client.util.PatchUtils.patch(
                        V1Deployment.class,
                        () -> appsV1Api.patchNamespacedDeployment(
                            podName, 
                            pod.namespace(), 
                            patch
                        ).buildCall(null),
                        V1Patch.PATCH_FORMAT_STRATEGIC_MERGE_PATCH,
                        appsV1Api.getApiClient()
                    );
                    logToSystem("✅ Kubernetes Patch API call succeeded for deployment: " + podName);
                } catch (Exception e) {
                    logToSystem("ERROR: Failed to patch Kubernetes deployment: " + e.getMessage());
                    e.printStackTrace();
                }
            }

            // Update pod state with new limits and status back to Healthy
            podRegistry.compute(podName, (key, currentPod) -> {
                if (currentPod == null) return null;
                logToSystem("🛠️ Patch Applied: Memory limits scaled " + currentPod.memoryLimit() + " -> " + targetMemory 
                    + " | CPU limits scaled " + currentPod.cpuLimit() + " -> " + targetCpu);
                return new Pod(currentPod.name(), currentPod.namespace(), targetMemory, targetCpu, "Healthy", crashCount);
            });
        }

        return getSimulationState();
    }

    private HealingResponse generateFallbackResponse(Pod pod, CrashEvent event, int crashCount) {
        String diagnosis = "Rule-based analysis (AI fallback).";
        String recommendedMemory = pod.memoryLimit();
        String recommendedCpu = pod.cpuLimit();
        boolean requiresHumanEscalation = (crashCount >= 3) || event.logSnippet().contains("FileNotFoundException") || event.logSnippet().contains("AccessDenied");

        if (event.logSnippet().contains("OutOfMemoryError")) {
            diagnosis += " OutOfMemoryError detected in logs. Recommending RAM upgrade to 2Gi.";
            recommendedMemory = "2Gi";
        } else if (event.logSnippet().contains("CPU starvation")) {
            diagnosis += " CPU starvation detected in logs. Recommending CPU upgrade to 1500m.";
            recommendedCpu = "1500m";
        } else {
            diagnosis += " Generic crash loop detected. Restarting pod with default config.";
        }

        String patchYaml = String.format("""
            apiVersion: apps/v1
            kind: Deployment
            metadata:
              name: %s
              namespace: %s
            spec:
              template:
                spec:
                  containers:
                  - name: app
                    resources:
                      limits:
                        memory: "%s"
                        cpu: "%s"
            """, pod.name(), event.namespace(), recommendedMemory, recommendedCpu);

        return new HealingResponse(diagnosis, recommendedMemory, recommendedCpu, patchYaml, requiresHumanEscalation);
    }

    private ChatClient getChatClientForApiKey(String apiKey) {
        com.google.genai.Client client = com.google.genai.Client.builder()
            .apiKey(apiKey)
            .build();
        org.springframework.ai.google.genai.GoogleGenAiChatModel chatModel = 
            org.springframework.ai.google.genai.GoogleGenAiChatModel.builder()
                .genAiClient(client)
                .build();
        
        return ChatClient.builder(chatModel)
            .defaultSystem("""
                You are an expert Kubernetes Site Reliability Engineer (SRE).
                You analyze container crash logs, diagnose the root cause, and provide a self-healing action.
                Your response MUST follow the specified JSON schema.
                Ensure you provide:
                1. A brief explanation/diagnosis of what went wrong (under 'diagnosis').
                2. Recommended memory limit (under 'recommendedMemory') e.g. "2Gi" if it was OOM, or keep same.
                3. Recommended CPU limit (under 'recommendedCpu') e.g. "1000m" if CPU starvation, or keep same.
                4. A valid Kubernetes YAML deployment patch in 'patchYaml' field targeting the 'app' container resources.
                5. An escalation flag 'requiresHumanEscalation' set to true if the issue is a database credentials error (FileNotFound/AccessDenied) or config file missing, because code patches/resource limit modifications won't fix those.
                """)
            .build();
    }
}
