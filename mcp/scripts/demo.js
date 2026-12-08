import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";

const client = new Client({ name: "lenny-demo", version: "1.0.0" });
const remoteUrl = process.env.LENNY_MCP_URL ? new URL(process.env.LENNY_MCP_URL) : null;
const token = process.env.LENNY_MCP_TOKEN;

function demoTransport() {
  if (!remoteUrl) {
    return new StdioClientTransport({
      command: process.execPath,
      args: [fileURLToPath(new URL("../src/index.js", import.meta.url))],
      env: process.env.LENNY_API_URL ? { LENNY_API_URL: process.env.LENNY_API_URL } : {},
    });
  }
  if (remoteUrl.protocol !== "https:" || remoteUrl.username || remoteUrl.password || remoteUrl.search || remoteUrl.hash || !token) {
    throw new Error("Set LENNY_MCP_URL to an HTTPS MCP endpoint and supply LENNY_MCP_TOKEN.");
  }
  return new StreamableHTTPClientTransport(remoteUrl, {
    requestInit: { headers: { Authorization: "Bearer " + token }, redirect: "error" },
  });
}

async function checkRemoteBoundary() {
  const options = { method: "POST", redirect: "error", signal: AbortSignal.timeout(8000) };
  for (const [headers, status] of [
    [{}, 401],
    [{ Authorization: "Bearer invalid-demo-token" }, 401],
    [{ Authorization: "Bearer " + token, Origin: "https://example.test" }, 403],
  ]) {
    const response = await fetch(remoteUrl, { ...options, headers });
    await response.body?.cancel();
    assert.equal(response.status, status);
  }
  console.log("Hosted access checks passed for missing and invalid tokens and an unapproved origin.");
}

async function call(name, args = {}) {
  const result = await client.callTool({ name, arguments: args });
  if (result.isError) throw new Error(name + ": " + (result.structuredContent?.message ?? result.content[0]?.text));
  assert.ok(result.structuredContent, name + " must return structured MCP data");
  return result.structuredContent;
}

try {
  await client.connect(demoTransport());
  if (remoteUrl) await checkRemoteBoundary();
  const { tools } = await client.listTools();
  assert.deepEqual(tools.map((tool) => tool.name).sort(), [
    "check_backend_health", "get_api_contract", "list_categories", "search_providers",
  ]);
  console.log("Connected to Lenny MCP. Tools:", tools.map((tool) => tool.name).join(", "));

  const health = await call("check_backend_health");
  console.log("Backend liveness:", health.status, "(HTTP " + health.httpStatus + ")");
  assert.equal(health.status, "UP");

  const { categories } = await call("list_categories");
  assert.ok(categories.length > 0);
  console.log("Live category catalog:", categories.length, "top-level categories");

  const plumbing = categories.find((category) => category.name.en.toLowerCase() === "plumbing");
  if (plumbing) {
    console.log("Category example:", plumbing.name.en, "/", plumbing.name.am);
    const result = await call("search_providers", { categoryId: plumbing.id, serviceArea: "Bole", size: 3 });
    console.log("Plumbing in Bole:", result.totalItems, "matching providers");
  }
  const providerPage = await call("search_providers", { size: 3 });
  console.log("Provider discovery:", providerPage.totalItems, "approved providers");
  for (const provider of providerPage.items) {
    console.log(" -", provider.fullName ?? provider.providerId, "|", provider.serviceArea);
  }
  const example = providerPage.items.find((provider) =>
    provider.available && provider.categories.length && (provider.coversAllAddisAbaba || provider.districts?.length));
  if (example) {
    const serviceArea = example.coversAllAddisAbaba ? "Bole" : example.districts[0].name;
    const category = example.categories[0];
    const recommended = await call("search_providers", { categoryId: category.id, serviceArea, sort: "recommended", size: 3 });
    console.log("Recommended for", category.name.en, "in", serviceArea + ":", recommended.totalItems, "matches");
    for (const provider of recommended.items) {
      console.log(" -", provider.fullName ?? provider.providerId, "| Score:", provider.recommendation?.matchScore ?? "unavailable");
    }
  }

  const contract = await call("get_api_contract", { topic: "recurring_bookings" });
  const proposal = contract.operations.find((operation) => operation.method === "POST" && operation.path.endsWith("/proposals"));
  assert.ok(proposal?.request.some((body) => body.fields.some((field) => field.name === "weeklyOccurrences")));
  console.log("Recurring bookings use", proposal.method, proposal.path, "with weeklyOccurrences.");
  const rescheduling = await call("get_api_contract", { topic: "rescheduling" });
  assert.equal(rescheduling.operations.filter((operation) => operation.path.endsWith("/respond")).length, 2);
  console.log("Live MCP demo passed over", remoteUrl ? "Streamable HTTP." : "stdio.");
} catch (error) {
  console.error("Lenny MCP demo failed:", error.message);
  process.exitCode = 1;
} finally {
  await client.close();
}
