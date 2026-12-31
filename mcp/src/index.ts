import { McpServer } from "@modelcontextprotocol/sdk/server/mcp.js";
import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { ReadrClient } from "./client.js";
import { registerTools } from "./tools.js";

try {
  const client = new ReadrClient();
  const server = new McpServer({ name: "readr", version: "1.0.0" });
  registerTools(server, client);
  const transport = new StdioServerTransport();
  const cleanup = () => { void client.close(); };
  transport.onclose = cleanup;
  process.once("SIGINT", cleanup);
  process.once("SIGTERM", cleanup);
  await server.connect(transport);
} catch (error) {
  console.error("ReadR MCP:", error instanceof Error ? error.message : "Startup failed");
  process.exitCode = 1;
}
