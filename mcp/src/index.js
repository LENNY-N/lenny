import { StdioServerTransport } from "@modelcontextprotocol/sdk/server/stdio.js";
import { createServer } from "./server.js";

try {
  const server = createServer({ origin: process.env.LENNY_API_URL });
  await server.connect(new StdioServerTransport());
} catch (error) {
  console.error("Lenny MCP startup failed:", error.message);
  process.exitCode = 1;
}
