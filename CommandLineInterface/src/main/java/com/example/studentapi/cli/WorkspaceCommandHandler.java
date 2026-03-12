package com.example.studentapi.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles all workspace-related CLI commands.
 * Maps CLI input to REST API calls on POST /workspace/create.
 */
public class WorkspaceCommandHandler {

    private static final Logger logger = LoggerFactory.getLogger(WorkspaceCommandHandler.class);

    private final ApiClient apiClient;
    private final ObjectMapper objectMapper;

    public WorkspaceCommandHandler(ApiClient apiClient) {
        this.apiClient = apiClient;
        this.objectMapper = new ObjectMapper();
    }

    public void handle(CommandParser cmd) {
        logger.debug("Handling workspace command: {}", cmd.getAction());
        switch (cmd.getAction()) {
            case "create":
                handleCreate(cmd);
                break;

            default:
                logger.warn("Unknown workspace command: {}", cmd.getAction());
                System.out.println("Unknown workspace command: " + cmd.getAction());
                System.out.println("Available: workspace create --name <name> --desc <desc> --tech <stack>");
                break;
        }
    }

    /**
     * workspace create --name <name> --desc <description> --tech <techStack>
     * Maps to: POST /workspace/create
     */
    private void handleCreate(CommandParser cmd) {
        String name = cmd.requireArg("name");
        String desc = cmd.hasArg("desc") ? cmd.getArg("desc") : null;
        String tech = cmd.hasArg("tech") ? cmd.getArg("tech") : null;

        logger.info("Creating workspace: name={}, desc={}, tech={}", name, desc, tech);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("projectName", name);
        if (desc != null) body.put("description", desc);
        if (tech != null) body.put("techStack", tech);
        body.put("status", true);

        System.out.println("Creating workspace '" + name + "'...");

        ApiClient.ApiResponse response = apiClient.post("/workspace/create", body);

        if (response.isSuccess()) {
            logger.info("Workspace created successfully: {}", extractField(response.getBody(), "id"));
            Map<String, String> info = new LinkedHashMap<>();
            info.put("Workspace ID", extractField(response.getBody(), "id"));
            info.put("Project Name", extractField(response.getBody(), "projectName"));
            info.put("Tech Stack", extractField(response.getBody(), "techStack"));
            String location = extractField(response.getBody(), "location");
            if (location != null && !"N/A".equals(location)) {
                info.put("Location", location);
            }
            ResponsePrinter.printSuccessSummary(apiClient, response, "WORKSPACE CREATED SUCCESSFULLY", info);

            // Auto-cd hint
            if (location != null && !"N/A".equals(location)) {
                System.out.println();
                System.out.println("💡 To work in this workspace, run:");
                System.out.println("   cd " + location);
            }
        } else {
            logger.error("Workspace creation failed: status={}", response.getStatusCode());
            ResponsePrinter.printResponse(apiClient, response);
        }
    }

    private String extractField(String json, String fieldName) {
        try {
            JsonNode node = objectMapper.readTree(json);
            JsonNode field = node.get(fieldName);
            if (field != null) return field.asText();
        } catch (Exception ignored) {}
        return "N/A";
    }
}
