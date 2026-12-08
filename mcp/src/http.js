import { createServer as createHttpServer } from "node:http";
import { pathToFileURL } from "node:url";
import { StreamableHTTPServerTransport } from "@modelcontextprotocol/sdk/server/streamableHttp.js";
import { backendOrigin } from "./backend.js";
import { createServer } from "./server.js";

const MAX_REQUEST_BYTES = 64 * 1024;
const MAX_IN_FLIGHT = 16;

function jsonError(response, status, message, code = -32000) {
  response.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
  response.end(JSON.stringify({ jsonrpc: "2.0", error: { code, message }, id: null }));
}

async function readRequest(request, response) {
  const chunks = [];
  let length = 0;
  for await (const chunk of request.iterator({ destroyOnReturn: false })) {
    length += chunk.length;
    if (length > MAX_REQUEST_BYTES) {
      jsonError(response, 413, "MCP request exceeds the size limit.");
      request.resume();
      return;
    }
    chunks.push(chunk);
  }
  try {
    return JSON.parse(Buffer.concat(chunks, length).toString("utf8"));
  } catch {
    jsonError(response, 400, "Invalid JSON.", -32700);
  }
}

export function createHttpApp(options = {}) {
  backendOrigin(options.origin, options.allowComposeBackend);
  if (options.publicOrigin) backendOrigin(options.publicOrigin);
  let inFlight = 0;
  return createHttpServer({ requestTimeout: 12000, headersTimeout: 5000 }, async (request, response) => {
    if (request.url !== "/mcp") {
      jsonError(response, 404, "Unknown endpoint.");
      return;
    }
    if (request.headers.origin !== undefined) {
      jsonError(response, 403, "Origin is not allowed.");
      return;
    }
    if (request.method !== "POST") {
      response.setHeader("Allow", "POST");
      jsonError(response, 405, "Use POST for MCP requests.");
      return;
    }
    if (!/^application\/json(?:\s*;|$)/i.test(request.headers["content-type"] ?? "")) {
      jsonError(response, 415, "Send application/json.");
      return;
    }
    if (Number(request.headers["content-length"]) > MAX_REQUEST_BYTES) {
      jsonError(response, 413, "MCP request exceeds the size limit.");
      return;
    }
    if (inFlight >= MAX_IN_FLIGHT) {
      response.setHeader("Retry-After", "1");
      jsonError(response, 503, "The MCP service is busy. Try again shortly.");
      return;
    }
    inFlight++;
    let server;
    let disconnected = false;
    response.once("close", () => {
      disconnected = true;
      inFlight--;
      if (server) void server.close().catch(() => {});
    });
    try {
      const body = await readRequest(request, response);
      if (body === undefined || disconnected) return;
      server = createServer(options);
      const transport = new StreamableHTTPServerTransport({ sessionIdGenerator: undefined, enableJsonResponse: true });
      await server.connect(transport);
      if (disconnected) return;
      await transport.handleRequest(request, response, body);
    } catch {
      if (!response.headersSent && !response.destroyed) jsonError(response, 500, "MCP request failed.", -32603);
    }
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const app = createHttpApp({
    origin: process.env.LENNY_API_URL,
    publicOrigin: process.env.LENNY_PUBLIC_API_URL,
    allowComposeBackend: process.env.LENNY_MCP_ALLOW_COMPOSE_BACKEND === "true",
  });
  const port = Number(process.env.LENNY_MCP_PORT ?? "3100");
  app.listen(port, process.env.LENNY_MCP_BIND_ADDRESS ?? "127.0.0.1");
  process.once("SIGTERM", () => app.close());
}
