package com.example.studentapi.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles all workflow-related CLI commands.
 * Maps CLI input to REST API calls on /workflow/* endpoints.
 *
 * For the APPROVE command, implements an interactive orchestrator that
 * polls workflow status and walks through each agent's approval lifecycle.
 */
public class WorkflowCommandHandler {

    private static final Logger logger = LoggerFactory.getLogger(WorkflowCommandHandler.class);

    private final ApiClient apiClient;
    private final ObjectMapper objectMapper;

    public WorkflowCommandHandler(ApiClient apiClient) {
        this.apiClient = apiClient;
        this.objectMapper = new ObjectMapper();
    }

    public void handle(CommandParser cmd) {
        logger.debug("Handling workflow command: {}", cmd.getAction());
        switch (cmd.getAction()) {
            case "start":
                handleStart(cmd);
                break;

            case "status":
                handleStatus(cmd);
                break;

            case "approve":
                handleApprove(cmd);
                break;

            case "all":
                handleAll();
                break;

            case "revert":
                handleRevert(cmd);
                break;

            case "output":
                handleOutput(cmd);
                break;

            default:
                logger.warn("Unknown workflow command: {}", cmd.getAction());
                System.out.println("Unknown workflow command: " + cmd.getAction());
                System.out.println("Available: start | status | approve | all | revert | output");
                break;
        }
    }

    /**
     * workflow start --workspace <id> --text <requirement>
     * workflow start --workspace <id> --file <filePath>
     * Maps to: POST /workflow/start
     */
    private void handleStart(CommandParser cmd) {
        Long workspaceId = cmd.requireLongArg("workspace");
        logger.info("Starting workflow for workspace {}", workspaceId);

        String requirementText;
        String inputFilePath = null;

        if (cmd.hasArg("file")) {
            // Read requirement from file
            String filePath = cmd.getArg("file");
            Path path = Paths.get(filePath);
            if (!Files.exists(path)) {
                logger.error("Requirement file not found: {}", filePath);
                System.out.println("[ERROR] File not found: " + filePath);
                return;
            }
            try {
                requirementText = Files.readString(path);
                inputFilePath = filePath;
            } catch (IOException e) {
                logger.error("Could not read requirement file: {}", filePath, e);
                System.out.println("[ERROR] Could not read file: " + e.getMessage());
                return;
            }
        } else if (cmd.hasArg("text")) {
            requirementText = cmd.getArg("text");
        } else {
            logger.error("No requirement text or file provided");
            System.out.println("[ERROR] Must provide either --text <requirement> or --file <filePath>");
            return;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspaceId);
        body.put("requirementText", requirementText);
        if (inputFilePath != null) body.put("inputFilePath", inputFilePath);
        if (cmd.hasArg("userstory")) body.put("userStoryText", cmd.getArg("userstory"));
        if (cmd.hasArg("agent")) body.put("agentName", cmd.getArg("agent"));

        System.out.println("Starting workflow for workspace " + workspaceId + "...");
        System.out.println();
        System.out.println("  ● INIT          → Agent initialized");
        System.out.println("  ● IN_PROGRESS   → 🤖 Copilot is thinking... generating output using agent.md...");
        System.out.flush();

        ApiClient.ApiResponse response = apiClient.post("/workflow/start", body);

        if (response.isSuccess()) {
            String state = extractField(response.getBody(), "state");
            String agentName = extractField(response.getBody(), "agentName");
            String reqId = extractField(response.getBody(), "requirementId");

            if ("IN_PROGRESS".equals(state)) {
                // Agent is running asynchronously — poll until it reaches IN_REVIEW or FAILED
                System.out.println("  ⏳ WAITING       → Agent '" + agentName + "' is running in the background...");
                System.out.flush();

                String finalState = pollUntilComplete(workspaceId, Long.parseLong(reqId));

                if ("IN_REVIEW".equals(finalState)) {
                    System.out.println("  ● IN_REVIEW     → ✅ Agent output file successfully created and stored.");
                } else if ("FAILED".equals(finalState)) {
                    System.out.println("  ● FAILED        → ❌ Agent invocation failed. Check server logs.");
                } else {
                    System.out.println("  ● " + finalState + "       → Agent finished with state: " + finalState);
                }

                // Re-fetch latest status for display
                ApiClient.ApiResponse latestStatus = apiClient.get(
                        "/workflow/status/" + workspaceId + "/" + reqId);
                if (latestStatus.isSuccess()) {
                    response = latestStatus;
                }
            } else if ("IN_REVIEW".equals(state)) {
                System.out.println("  ● IN_REVIEW     → ✅ Agent output file successfully created and stored.");
            }

            System.out.println();
            Map<String, String> info = new LinkedHashMap<>();
            info.put("Workflow ID", extractField(response.getBody(), "id"));
            info.put("Workspace ID", extractField(response.getBody(), "workspaceId"));
            info.put("Requirement ID", extractField(response.getBody(), "requirementId"));
            info.put("Agent", extractField(response.getBody(), "agentName"));
            info.put("State", extractField(response.getBody(), "state"));
            ResponsePrinter.printSuccessSummary(apiClient, response, "WORKFLOW STARTED SUCCESSFULLY", info);
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * workflow status --workspace <id> --requirement <id>
     * Maps to: GET /workflow/status/{workspaceId}/{requirementId}
     */
    private void handleStatus(CommandParser cmd) {
        Long workspaceId = cmd.requireLongArg("workspace");
        Long requirementId = cmd.requireLongArg("requirement");
        logger.info("Fetching workflow status: workspace={}, requirement={}", workspaceId, requirementId);

        System.out.println("Fetching workflow status for workspace=" + workspaceId
                + ", requirement=" + requirementId + "...");

        ApiClient.ApiResponse response = apiClient.get(
                "/workflow/status/" + workspaceId + "/" + requirementId);

        if (response.isSuccess()) {
            Map<String, String> info = new LinkedHashMap<>();
            info.put("Agent", extractField(response.getBody(), "agentName"));
            info.put("State", extractField(response.getBody(), "state"));
            info.put("Sequence", extractField(response.getBody(), "sequenceNumber"));
            info.put("Completion", extractField(response.getBody(), "completionStatus"));
            ResponsePrinter.printSuccessSummary(apiClient, response, "WORKFLOW STATUS", info);
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * workflow approve --workspace <id> --requirement <id>
     *                  [--decision <APPROVE|REJECT|REWORK>]
     *                  [--comments <comments>] [--userstory <id>]
     *
     * Maps to: POST /workflow/approve
     *
     * Auto-determines current agent from workflow status (no --agent needed).
     * Shows visible state transitions: INIT -> IN_PROGRESS -> IN_REVIEW.
     * On APPROVE, auto-advances to next agent.
     */
    private void handleApprove(CommandParser cmd) {
        Long workspaceId = cmd.requireLongArg("workspace");
        Long requirementId = cmd.requireLongArg("requirement");
        logger.info("Approve workflow: workspace={}, requirement={}", workspaceId, requirementId);

        // Fetch current workflow status
        ApiClient.ApiResponse statusResponse = apiClient.get(
                "/workflow/status/" + workspaceId + "/" + requirementId);

        if (!statusResponse.isSuccess()) {
            System.out.println("\n[ERROR] Could not fetch workflow status.");
            ResponsePrinter.printResponse(apiClient, statusResponse);
            return;
        }

        // Display current status with visible state transitions
        String currentState = extractField(statusResponse.getBody(), "state");
        String currentAgent = extractField(statusResponse.getBody(), "agentName");
        String sequenceNum = extractField(statusResponse.getBody(), "sequenceNumber");

        System.out.println();
        System.out.println("┌─── WORKFLOW STATUS ───────────────────────────────");
        System.out.println("│  Agent      : " + currentAgent + " (#" + sequenceNum + ")");
        System.out.println("│  State      : " + currentState);
        System.out.println("│");
        System.out.println("│  State Flow : INIT → IN_PROGRESS → IN_REVIEW");
        System.out.println("│              " + getStateProgressDisplay(currentState));
        System.out.println("└───────────────────────────────────────────────────");

        if ("INIT".equals(currentState) || "IN_PROGRESS".equals(currentState)) {
            System.out.println("\n[INFO] Agent '" + currentAgent + "' is still in state: " + currentState);
            System.out.println("       🤖 Copilot is thinking... agent output is being generated.");
            System.out.println("       Please wait for it to reach IN_REVIEW state.");

            // Poll until agent finishes
            String finalState = pollUntilComplete(workspaceId, requirementId);
            if ("IN_REVIEW".equals(finalState)) {
                System.out.println("       ✅ Agent reached IN_REVIEW. You can now approve.");
                promptUserDecision(workspaceId, requirementId, currentAgent, cmd);
            } else if ("FAILED".equals(finalState)) {
                System.out.println("       ❌ Agent failed. Check server logs.");
            }
            return;
        }

        if ("FAILED".equals(currentState)) {
            System.out.println("\n[ERROR] Agent '" + currentAgent + "' has FAILED.");
            System.out.println("        Check server logs for details. You may need to restart the workflow.");
            return;
        }

        if ("APPROVED".equals(currentState) || "REJECTED".equals(currentState)) {
            System.out.println("\n[INFO] Workflow is in terminal state: " + currentState);
            System.out.println("       No further transitions are possible.");
            return;
        }

        if ("IN_REVIEW".equals(currentState)) {
            promptUserDecision(workspaceId, requirementId, currentAgent, cmd);
        } else if ("REWORK".equals(currentState)) {
            System.out.println("\n[INFO] Agent '" + currentAgent + "' is being reworked.");
            System.out.println("       🤖 Copilot is thinking... agent output is being regenerated.");
        }
    }

    /**
     * Returns a visual progress indicator for the current state.
     */
    private String getStateProgressDisplay(String state) {
        return switch (state) {
            case "INIT" ->        "  ● ─── ○ ─── ○   (Initializing)";
            case "IN_PROGRESS" -> "  ✓ ─── ● ─── ○   (Copilot is thinking...)";
            case "IN_REVIEW" ->   "  ✓ ─── ✓ ─── ●   (Awaiting your review)";
            case "APPROVED" ->    "  ✓ ─── ✓ ─── ✓   (Approved ✅)";
            case "REJECTED" ->    "  ✓ ─── ✓ ─── ✗   (Rejected ❌)";
            case "REWORK" ->      "  ✓ ─── ↺ ─── ○   (Reworking...)";
            case "FAILED" ->      "  ✓ ─── ✗ ─── ○   (Failed ❌)";
            default ->            "  ? ─── ? ─── ?   (" + state + ")";
        };
    }

    /**
     * Prompt the user to choose APPROVE, REJECT, or REWORK when the agent is IN_REVIEW.
     * If --decision was already provided on the command line, use that instead.
     * On APPROVE, the backend auto-advances to the next agent.
     */
    private void promptUserDecision(Long workspaceId, Long requirementId, String agentName, CommandParser cmd) {
        logger.debug("Prompting user decision for agent={}, workspace={}, requirement={}", agentName, workspaceId, requirementId);
        String decision;
        String comments = null;

        if (cmd.hasArg("decision")) {
            // Decision was provided on the command line
            decision = cmd.getArg("decision").toUpperCase();
            comments = cmd.hasArg("comments") ? cmd.getArg("comments") : null;
        } else {
            // Interactive: prompt the user
            System.out.println("\n╔═══════════════════════════════════════════════════╗");
            System.out.println("║  Agent '" + agentName + "' is IN_REVIEW");
            System.out.println("║  Choose an action:                                 ");
            System.out.println("║    1. APPROVE  - Approve and move to next agent    ");
            System.out.println("║    2. REJECT   - Reject the workflow               ");
            System.out.println("║    3. REWORK   - Send back for rework              ");
            System.out.println("╚═══════════════════════════════════════════════════╝");
            System.out.print("\nEnter decision (APPROVE/REJECT/REWORK): ");
            System.out.flush();

            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
                decision = reader.readLine();
                if (decision == null || decision.isBlank()) {
                    System.out.println("[ERROR] No decision provided. Aborting.");
                    return;
                }
                decision = decision.trim().toUpperCase();

                if ("REWORK".equals(decision)) {
                    System.out.print("Enter rework comments: ");
                    System.out.flush();
                    comments = reader.readLine();
                }
            } catch (IOException e) {
                logger.error("Could not read user input for decision", e);
                System.out.println("[ERROR] Could not read input: " + e.getMessage());
                return;
            }
        }

        if (!"APPROVE".equals(decision) && !"REJECT".equals(decision) && !"REWORK".equals(decision)) {
            logger.warn("Invalid decision provided: {}", decision);
            System.out.println("[ERROR] Invalid decision: " + decision + ". Must be APPROVE, REJECT, or REWORK.");
            return;
        }

        System.out.println("\n[Orchestrator] Applying decision: " + decision + " for agent '" + agentName + "'...");
        if ("APPROVE".equals(decision)) {
            System.out.println("🤖 Copilot is thinking... generating the next agent's output file...");
        } else if ("REWORK".equals(decision)) {
            System.out.println("🤖 Copilot is thinking... regenerating agent output with rework comments...");
            System.out.println("   Inputs: reviewer comments + previous output + original input");
        }
        System.out.flush();
        ApiClient.ApiResponse response = callApproveApi(workspaceId, requirementId, decision, comments, cmd);

        if (response.isSuccess()) {
            String newAgent = extractField(response.getBody(), "agentName");
            String newState = extractField(response.getBody(), "state");
            boolean isComplete = "true".equals(extractField(response.getBody(), "completionStatus"));
            String newReqId = extractField(response.getBody(), "requirementId");

            if ("APPROVE".equals(decision)) {
                if (isComplete) {
                    System.out.println("✅ All agents complete! Pipeline finished successfully.");
                } else if ("IN_PROGRESS".equals(newState)) {
                    // Next agent is running asynchronously — poll until done
                    System.out.println("⏳ Next agent '" + newAgent + "' is running in the background...");
                    System.out.flush();

                    String finalState = pollUntilComplete(workspaceId, Long.parseLong(newReqId));

                    if ("IN_REVIEW".equals(finalState)) {
                        System.out.println("✅ Agent output file successfully created and stored.");
                    } else if ("FAILED".equals(finalState)) {
                        System.out.println("❌ Agent invocation failed. Check server logs.");
                    } else {
                        System.out.println("Agent finished with state: " + finalState);
                    }

                    // Re-fetch for display
                    ApiClient.ApiResponse latestStatus = apiClient.get(
                            "/workflow/status/" + workspaceId + "/" + newReqId);
                    if (latestStatus.isSuccess()) {
                        newAgent = extractField(latestStatus.getBody(), "agentName");
                        newState = extractField(latestStatus.getBody(), "state");
                        isComplete = "true".equals(extractField(latestStatus.getBody(), "completionStatus"));
                    }
                    System.out.println("   Next agent: " + newAgent + " | State: " + newState);
                } else {
                    System.out.println("✅ Agent output file successfully created and stored.");
                    System.out.println("   Next agent: " + newAgent + " | State: " + newState);
                }
            } else if ("REWORK".equals(decision)) {
                if ("IN_PROGRESS".equals(newState)) {
                    // Rework agent is running asynchronously — poll until done
                    System.out.println("⏳ Agent '" + newAgent + "' is reworking in the background...");
                    System.out.flush();

                    String finalState = pollUntilComplete(workspaceId, Long.parseLong(newReqId));

                    if ("IN_REVIEW".equals(finalState)) {
                        System.out.println("✅ Agent rework complete. Output regenerated.");
                    } else if ("FAILED".equals(finalState)) {
                        System.out.println("❌ Agent rework failed. Check server logs.");
                    } else {
                        System.out.println("Agent rework finished with state: " + finalState);
                    }

                    // Re-fetch for display
                    ApiClient.ApiResponse latestStatus = apiClient.get(
                            "/workflow/status/" + workspaceId + "/" + newReqId);
                    if (latestStatus.isSuccess()) {
                        newAgent = extractField(latestStatus.getBody(), "agentName");
                        newState = extractField(latestStatus.getBody(), "state");
                    }
                } else {
                    System.out.println("✅ Agent rework complete. Output regenerated.");
                }
                System.out.println("   Agent: " + newAgent + " | State: " + newState);
            }

            Map<String, String> info = new LinkedHashMap<>();
            info.put("Agent", newAgent);
            info.put("State", newState);
            info.put("Completed", String.valueOf(isComplete));
            ResponsePrinter.printSuccessSummary(apiClient, response, "DECISION APPLIED SUCCESSFULLY", info);
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * Build and send the approve API request.
     * agentNumber is no longer required — backend auto-determines from status.
     */
    private ApiClient.ApiResponse callApproveApi(Long workspaceId, Long requirementId,
                                                  String decision, String comments, CommandParser cmd) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspaceId);
        body.put("requirementId", requirementId);
        body.put("decision", decision);
        if (comments != null && !comments.isBlank()) body.put("comments", comments);
        if (cmd.hasArg("userstory")) {
            try {
                body.put("userStoryId", Long.parseLong(cmd.getArg("userstory")));
            } catch (NumberFormatException ignored) {}
        }

        return apiClient.post("/workflow/approve", body);
    }

    /**
     * workflow all
     * Maps to: GET /workflow/all
     */
    private void handleAll() {
        logger.info("Fetching all workflows");
        System.out.println("Fetching all workflows...");

        ApiClient.ApiResponse response = apiClient.get("/workflow/all");

        if (response.isSuccess()) {
            try {
                com.fasterxml.jackson.databind.JsonNode arr = objectMapper.readTree(response.getBody());
                if (arr.isArray()) {
                    System.out.println();
                    System.out.println("┌─── ALL WORKFLOWS (" + arr.size() + " found) ───");
                    for (com.fasterxml.jackson.databind.JsonNode wf : arr) {
                        String id = wf.has("id") ? wf.get("id").asText() : "?";
                        String agent = wf.has("agentName") ? wf.get("agentName").asText() : "?";
                        String state = wf.has("state") ? wf.get("state").asText() : "?";
                        String wsId = wf.has("workspaceId") ? wf.get("workspaceId").asText() : "?";
                        System.out.println("│  #" + id + "  workspace=" + wsId + "  agent=" + agent + "  state=" + state);
                    }
                    System.out.println("└────────────────────────────────────────────────────");
                } else {
                    ResponsePrinter.printResponse(apiClient, response);
                }
            } catch (Exception e) {
                ResponsePrinter.printResponse(apiClient, response);
            }
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * workflow revert --workspace <id> --requirement <id> --version <version>
     * Maps to: POST /workflow/revert
     */
    private void handleRevert(CommandParser cmd) {
        Long workspaceId = cmd.requireLongArg("workspace");
        Long requirementId = cmd.requireLongArg("requirement");
        int version = cmd.requireIntArg("version");
        logger.info("Reverting workflow: workspace={}, requirement={}, version={}", workspaceId, requirementId, version);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspaceId);
        body.put("requirementId", requirementId);
        body.put("version", version);

        System.out.println("Reverting workflow to version " + version + "...");

        ApiClient.ApiResponse response = apiClient.post("/workflow/revert", body);

        if (response.isSuccess()) {
            Map<String, String> info = new LinkedHashMap<>();
            info.put("Agent", extractField(response.getBody(), "agentName"));
            info.put("State", extractField(response.getBody(), "state"));
            info.put("Sequence", extractField(response.getBody(), "sequenceNumber"));
            info.put("Reverted To", "v" + version);
            ResponsePrinter.printSuccessSummary(apiClient, response, "WORKFLOW REVERTED SUCCESSFULLY", info);
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * workflow output --agent <1-10> --workspace <id> --requirement <id> [--userstory <id>]
     * Maps to: GET /workflow/agent-output?agentNumber=&workspaceId=&requirementId=&userStoryId=
     */
    private void handleOutput(CommandParser cmd) {
        int agentNumber = cmd.requireIntArg("agent");
        Long workspaceId = cmd.requireLongArg("workspace");
        Long requirementId = cmd.requireLongArg("requirement");
        logger.info("Fetching agent output: agent={}, workspace={}, requirement={}", agentNumber, workspaceId, requirementId);

        StringBuilder url = new StringBuilder();
        url.append("/workflow/agent-output?agentNumber=").append(agentNumber);
        url.append("&workspaceId=").append(workspaceId);
        url.append("&requirementId=").append(requirementId);

        if (cmd.hasArg("userstory")) {
            Long userStoryId = Long.parseLong(cmd.getArg("userstory"));
            url.append("&userStoryId=").append(userStoryId);
        }

        System.out.println("Fetching output for Agent #" + agentNumber
                + " (workspace=" + workspaceId + ", requirement=" + requirementId + ")...");

        ApiClient.ApiResponse response = apiClient.get(url.toString());

        if (response.isSuccess()) {
            // Extract the content field and display it nicely
            String content = extractField(response.getBody(), "content");
            if (content != null && !"unknown".equals(content) && !"null".equals(content)) {
                System.out.println();
                System.out.println(content);
            } else {
                ResponsePrinter.printResponse(apiClient, response);
            }
        } else {
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    /**
     * Poll the workflow status endpoint until the agent leaves IN_PROGRESS state.
     * Returns the final state (e.g., IN_REVIEW, FAILED).
     */
    private String pollUntilComplete(Long workspaceId, Long requirementId) {
        int pollIntervalMs = 5000; // 5 seconds between polls
        int maxAttempts = 240;     // up to ~20 minutes
        int dots = 0;

        for (int i = 0; i < maxAttempts; i++) {
            try {
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "INTERRUPTED";
            }

            ApiClient.ApiResponse statusResp = apiClient.get(
                    "/workflow/status/" + workspaceId + "/" + requirementId);

            if (statusResp.isSuccess()) {
                String state = extractField(statusResp.getBody(), "state");
                if (!"IN_PROGRESS".equals(state) && !"INIT".equals(state)) {
                    System.out.println(); // newline after dots
                    return state;
                }
            }

            // Print progress dots
            System.out.print(".");
            dots++;
            if (dots % 60 == 0) System.out.println();
            System.out.flush();
        }

        System.out.println();
        return "TIMEOUT";
    }

    /**
     * Extract a top-level field value from a JSON string.
     */
    private String extractField(String json, String fieldName) {
        try {
            JsonNode node = objectMapper.readTree(json);
            JsonNode field = node.get(fieldName);
            if (field != null) {
                return field.asText();
            }
        } catch (Exception ignored) {}
        return "unknown";
    }
}
