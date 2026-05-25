# ☸️ AI-Powered Kubernetes Self-Healing SRE Agent

An automated Site Reliability Engineer (SRE) agent powered by **Spring Boot**, **Spring AI (Google Gemini)**, and the official **Kubernetes Java Client**. 

The agent monitors active deployments on a local Kubernetes cluster, detects container crashes (like `OOMKilled` or performance deadlocks), retrieves pod logs, uses AI to diagnose the root cause, and applies live **Strategic Merge Patches** to deployments in real time. It features a safety gate that suspends auto-patches and dispatches critical escalation tickets to Slack/PagerDuty upon reaching a 3-crash threshold or detecting unfixable configuration errors.

Includes a premium, interactive **glassmorphic dark-mode web dashboard** with real-time state machine transitions and simulated manual crash controllers.

---

## 🛠️ Architecture & Tech Stack

* **Core**: Java 23 & Spring Boot 3.4.0
* **AI Diagnostics**: Spring AI Google GenAI (`spring-ai-starter-model-google-genai`)
* **Kubernetes Orchestration**: Official Kubernetes Java Client (v21.0.0)
* **Frontend Dashboard**: Vanilla HTML5/CSS3 styled with premium HSL dark-mode palettes, glassmorphism blur filters, scanner animations, and CSS shake transitions.
* **Telemetries**: Multi-threaded background watcher loops monitoring Kubernetes pod restart counters.

---

## 🌟 Key Features

1. **AI-Powered Diagnostics**:
   * Analyzes stderr container logs to pinpoint resource exhaustion or software bugs.
   * Dynamically formulates Kubernetes-compliant strategic merge patch recommendations.
2. **Strategic Merge Patching**:
   * Uses `PatchUtils.patch` to update container resource CPU and Memory limits directly on the live cluster.
3. **Escalation safety gates**:
   * Halts automatic patching if a pod crashes 3 or more times.
   * Auto-escalates configuration issues (e.g. database credentials errors) that cannot be resolved by memory or CPU adjustments.
4. **Rich Dashboard Console**:
   * **Live Topology Grid**: Renders real-time status of active deployment replicas.
   * **Telemetry Console**: Interactive simulator to choose target pods, trigger template errors, and write custom logs.
   * **SRE Diagnostics Panel**: Real-time rendering of Gemini AI diagnoses and live YAML patches.
   * **Live Terminal Logs**: Auto-scrolling terminal window displaying agent telemetries and cluster outputs.

---

## 🚀 Getting Started

### 1. Prerequisites
* **JDK 23** or newer.
* **Maven** (included in bootstrap folder).
* **Docker Desktop** (with Kubernetes enabled) or **Minikube**.

### 2. Deploy Mock Cluster Topology
Deploy the sample namespace, roles, and mock microservices (`web-frontend`, `payment-processor`, `auth-service`) onto your cluster:
```bash
kubectl apply -f deploy-mock-pods.yml
```

### 3. Configure Gemini API Key
To bypass startup key verification, the app defaults to a simulated fallback mode. You can supply a real Gemini key:
* **Option A (Persistent)**: Set your key in `src/main/resources/application.yml` or export:
  ```bash
  $env:SPRING_AI_GOOGLE_GENAI_API_KEY="your-key"
  ```
* **Option B (Session-Based)**: Paste your API key directly into the **Gemini Key** input field at the top of the Web Dashboard. It is stored securely in your browser's session storage and sent via header headers.

### 4. Build and Run
Start the application using the included PowerShell bootstrapper:
```powershell
powershell -ExecutionPolicy Bypass .\run.ps1
```
Or run Maven directly:
```bash
mvn spring-boot:run
```

The application will start on **`http://localhost:8080`**. Open this address in your browser to view the live dashboard.

---

## 🎮 Simulation Scenarios to Run

1. **Auto-Healing RAM Upgrade (OutOfMemoryError)**:
   * Select `web-frontend-7c9db4` and OOM template. Click trigger.
   * Watch the pod turn red (Crashing), transition to orange (Healing) while Gemini generates the patch, and resolve to green (Healthy) with its limits scaled from `512Mi` to `2Gi`.
2. **SRE Escalation Ticket (Configuration Error)**:
   * Select `auth-service-2a` and DB credentials template. Click trigger.
   * Watch it immediately lock into a magenta (Escalated) state because configuration errors cannot be resolved by patching limits.
3. **Threshold Gate (3 Crashes)**:
   * Repeatedly crash any pod. On the 3rd crash, the agent suspends auto-healing and locks the deployment into a human-attention Escalated status.
