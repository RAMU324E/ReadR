import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { ReadrClient } from "./client.js";
import { registerTools } from "./tools.js";

try {
  const server = new McpServer({ name: "readr", version: "1.0.0" });
  registerTools(server, new ReadrClient());
  await server.connect(new StdioServerTransport());
} catch (error) {
  console.error("ReadR MCP:", error instanceof Error ? error.message : "Startup failed");
  process.exitCode = 1;
}
