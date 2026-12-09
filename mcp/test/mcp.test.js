import assert from "node:assert/strict";
import { createServer as createHttpServer } from "node:http";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { Client } from "@modelcontextprotocol/sdk/client/index.js";
import { StdioClientTransport } from "@modelcontextprotocol/sdk/client/stdio.js";
import { InMemoryTransport } from "@modelcontextprotocol/sdk/inMemory.js";
import { StreamableHTTPClientTransport } from "@modelcontextprotocol/sdk/client/streamableHttp.js";
import { backendOrigin } from "../src/backend.js";
import { createHttpApp } from "../src/http.js";
import { createServer } from "../src/server.js";

const categoryId = "10000000-0000-4000-8000-000000000001";
const childId = "11000000-0000-4000-8000-000000000001";
const providerId = "f511d18c-13c5-4942-955a-71fc7b1d2d12";
const category = { id: categoryId, name: { en: "Plumbing", am: "ቧንቧ" } };
const provider = {
  providerId,
  gender: "FEMALE",
  fullName: "Example Provider",
  categories: [category],
  serviceArea: "All Addis Ababa",
  coversAllAddisAbaba: true,
  available: true,
  availability: [{ dayOfWeek: "FRIDAY", startTime: "09:00:00", endTime: "17:00:00" }],
  experienceYears: 6,
  ratingCount: 0,
  averageRating: null,
  recommendation: {
    matchScore: 81, locationPoints: 30, ratingPoints: 16, experiencePoints: 12, pricePoints: 15, reliabilityPoints: 8,
  },
  email: "private@example.test",
  dateOfBirth: "1990-01-01",
  exactLocation: "Private street address",
};
const page = { items: [provider], page: 0, size: 1, totalItems: 1, totalPages: 1, hasNext: false };
const defaultRoutes = {
  "/api/v1/categories": [{ ...category, subcategories: [{ id: childId, parentId: categoryId, name: { en: "Leak Repair", am: "ፍሳሽ" } }] }],
  "/api/v1/providers": page,
  "/api/v1/health": { status: "UP" },
};

async function fixture(t, overrides = {}) {
  const requests = [];
  const originServer = createHttpServer((req, res) => {
    const url = new URL(req.url, "http://127.0.0.1");
    requests.push({ method: req.method, url, authorization: req.headers.authorization });
    const route = { ...defaultRoutes, ...overrides }[url.pathname];
    if (typeof route === "function") {
      route(res);
      return;
    }
    res.writeHead(route ? 200 : 404, { "Content-Type": "application/json" });
    res.end(JSON.stringify(route ?? { message: "unknown route" }));
  });
  await new Promise((resolve) => originServer.listen(0, "127.0.0.1", resolve));
  t.after(async () => {
    const closing = new Promise((resolve) => originServer.close(resolve));
    originServer.closeAllConnections();
    await closing;
  });
  return { origin: "http://127.0.0.1:" + originServer.address().port, requests };
}

async function connect(t, origin, { stdio = false, timeoutMs } = {}) {
  const client = new Client({ name: "lenny-test", version: "1.0.0" });
  if (stdio) {
    await client.connect(new StdioClientTransport({
      command: process.execPath,
      args: [fileURLToPath(new URL("../src/index.js", import.meta.url))],
      env: { LENNY_API_URL: origin },
    }));
  } else {
    const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
    const server = createServer({ origin, timeoutMs });
    await server.connect(serverTransport);
    t.after(() => server.close());
    await client.connect(clientTransport);
  }
  t.after(() => client.close());
  return client;
}

const call = (client, name, args = {}) => client.callTool({ name, arguments: args });

test("a separate stdio process advertises exactly four read-only tools and returns structured catalog data", async (t) => {
  const { origin, requests } = await fixture(t);
  const client = await connect(t, origin, { stdio: true });
  assert.equal(client.getServerVersion().name, "lenny");
  const { tools } = await client.listTools();
  assert.deepEqual(tools.map((tool) => tool.name).sort(), ["check_backend_health", "get_api_contract", "list_categories", "search_providers"]);
  assert.ok(tools.every((tool) => tool.annotations.readOnlyHint && tool.inputSchema && tool.outputSchema));
  const result = await call(client, "list_categories");
  assert.equal(result.structuredContent.categories[0].name.am, "ቧንቧ");
  assert.equal(result.structuredContent.categories[0].subcategories[0].parentId, categoryId);
  assert.deepEqual(JSON.parse(result.content[0].text), result.structuredContent);
  assert.deepEqual(requests.map(({ method, url, authorization }) => [method, url.pathname, authorization]), [
    ["GET", "/api/v1/categories", undefined],
  ]);
});

test("provider search preserves Lenny ranking, maps filters, and returns only selected public fields", async (t) => {
  const { origin, requests } = await fixture(t);
  const client = await connect(t, origin);
  const result = await call(client, "search_providers", {
    categoryId, gender: "FEMALE", query: "የቧንቧ ሥራ & leak", serviceArea: "Bole", sort: "recommended", budgetMax: 550.50,
    requestedDate: "2026-12-18", startTime: "09:00", endTime: "11:00", size: 1,
  });
  assert.equal(result.isError, undefined);
  assert.match(result.structuredContent.availabilityNote, /checks it again/);
  const match = result.structuredContent.items[0];
  assert.equal(match.providerId, providerId);
  assert.equal(match.gender, "FEMALE");
  assert.equal(match.coversAllAddisAbaba, true);
  assert.equal(match.averageRating, null);
  assert.equal(match.recommendation.matchScore, 81);
  for (const field of ["email", "dateOfBirth", "exactLocation"]) assert.equal(field in match, false);
  assert.equal(requests[0].method, "GET");
  assert.equal(requests[0].url.pathname, "/api/v1/providers");
  assert.deepEqual(Object.fromEntries(requests[0].url.searchParams), {
    categoryId, gender: "FEMALE", q: "የቧንቧ ሥራ & leak", serviceArea: "Bole", sort: "recommended", budgetMax: "550.5",
    requestedDate: "2026-12-18", startTime: "09:00", endTime: "11:00", page: "0", size: "1",
  });
});

test("empty pages stay empty and ranking modes map to backend sort values", async (t) => {
  const { origin, requests } = await fixture(t, {
    "/api/v1/providers": { ...page, items: [], totalItems: 0, totalPages: 0 },
  });
  const client = await connect(t, origin);
  for (const [sort, upstreamSort] of [[undefined, "updatedAt,desc"], ["rating", "rating,desc"], ["experience", "experience,desc"]]) {
    const result = await call(client, "search_providers", sort ? { sort } : {});
    assert.deepEqual(result.structuredContent.items, []);
    assert.equal(result.structuredContent.totalItems, 0);
    assert.equal(requests.at(-1).url.searchParams.get("sort"), upstreamSort);
  }
});

test("invalid filters and injected input keys are rejected before any backend call", async (t) => {
  const { origin, requests } = await fixture(t);
  const client = await connect(t, origin);
  for (const args of [
    { size: 21 }, { page: -1 }, { categoryId: "not-a-uuid" }, { query: "  " }, { gender: "OTHER" },
    { requestedDate: "2026-02-30", startTime: "09:00", endTime: "10:00" },
    { requestedDate: "2026-12-18", startTime: "24:00", endTime: "10:00" },
    { requestedDate: "2026-12-18", startTime: "11:00", endTime: "10:00" },
    { startTime: "09:00" }, { sort: "recommended" },
    { sort: "recommended", categoryId, serviceArea: "Bole", available: false },
    { budgetMax: 500 }, { budgetMax: 500.001 }, { url: "https://example.test" },
  ]) {
    const result = await call(client, "search_providers", args);
    assert.equal(result.isError, true, JSON.stringify(args));
  }
  const badTopic = await call(client, "get_api_contract", { topic: "../../admin" });
  assert.equal(badTopic.isError, true);
  assert.equal(requests.length, 0);
});

test("schema lookup resolves known local references and reports routes absent on the chosen backend", async (t) => {
  const proposalPath = "/api/v1/providers/me/requests/{requestId}/proposals";
  const schemaRef = { $ref: "#/components/schemas/Proposal" };
  const spec = {
    openapi: "3.1.0",
    paths: {
      [proposalPath]: { post: {
        security: [{ bearerAuth: [] }],
        parameters: [{ name: "requestId", in: "path", required: true, schema: { type: "string", format: "uuid" } }],
        requestBody: { content: { "application/json": { schema: schemaRef } } },
        responses: { 200: { content: { "application/json": { schema: schemaRef } } } },
      } },
      "/api/v1/admin/secret": { get: { summary: "Unrelated operation" } },
    },
    components: {
      securitySchemes: { bearerAuth: { type: "http", scheme: "bearer" } },
      schemas: { Proposal: { type: "object", required: ["proposedPrice"], properties: {
        proposedPrice: { type: "number" }, weeklyOccurrences: { type: "integer" },
      } } },
    },
  };
  const { origin, requests } = await fixture(t, { "/v3/api-docs": spec });
  const client = await connect(t, origin);
  const result = await call(client, "get_api_contract", { topic: "recurring_bookings" });
  const data = result.structuredContent;
  assert.equal(data.operations.length, 1);
  assert.equal(data.unavailable.length, 4);
  assert.equal(data.source, origin + "/v3/api-docs");
  const [operation] = data.operations;
  assert.equal(operation.method, "POST");
  assert.equal(operation.authentication, "bearer");
  assert.equal(operation.parameters[0].format, "uuid");
  assert.deepEqual(operation.request[0].fields.map(({ name, required }) => [name, required]), [
    ["proposedPrice", true], ["weeklyOccurrences", false],
  ]);
  assert.equal(operation.response[0].type, "Proposal");
  assert.deepEqual(requests.map(({ method, url }) => [method, url.pathname]), [["GET", "/v3/api-docs"]]);
});

test("health reports UP, DOWN, and an unrecognized response without overstating readiness", async (t) => {
  for (const [httpStatus, status, expected] of [[200, "UP", "UP"], [503, "DOWN", "DOWN"], [200, "CUSTOM", "UNKNOWN"]]) {
    await t.test(expected, async (subtest) => {
      const { origin } = await fixture(subtest, {
        "/api/v1/health": (res) => res.writeHead(httpStatus, { "Content-Type": "application/json" }).end(JSON.stringify({ status })),
      });
      const client = await connect(subtest, origin);
      const result = await call(client, "check_backend_health");
      assert.equal(result.structuredContent.status, expected);
      assert.equal(result.structuredContent.httpStatus, httpStatus);
    });
  }
});

test("backend failures return bounded, actionable tool errors", async (t) => {
  const failures = [
    [429, "application/json", '{"message":"upstream detail"}', "RATE_LIMITED"],
    [502, "text/html", '<p>upstream detail</p>', "HTTP_ERROR"],
    [200, "text/html", '<p>upstream detail</p>', "INVALID_RESPONSE"],
    [200, "application/json", '{"badJson":', "INVALID_RESPONSE"],
    [200, "application/json", '{"items":null}', "INVALID_RESPONSE"],
    [200, "application/json", " ".repeat(4 * 1024 * 1024 + 1), "INVALID_RESPONSE"],
  ];
  for (const [status, contentType, body, code] of failures) {
    await t.test(status + " " + code, async (subtest) => {
      const { origin } = await fixture(subtest, {
        "/api/v1/providers": (res) => res.writeHead(status, { "Content-Type": contentType }).end(body),
      });
      const client = await connect(subtest, origin);
      const result = await call(client, "search_providers");
      assert.equal(result.isError, true);
      assert.equal(result.structuredContent.code, code);
      assert.doesNotMatch(result.content[0].text, /upstream detail|127\.0\.0\.1/);
    });
  }
});

test("redirects remain unfollowed and stalled backends time out", async (t) => {
  const { origin, requests } = await fixture(t, {
    "/api/v1/providers": (res) => res.writeHead(302, { Location: "/api/v1/admin/verifications" }).end(),
    "/api/v1/health": () => {},
  });
  const client = await connect(t, origin, { timeoutMs: 200 });
  const redirected = await call(client, "search_providers");
  assert.equal(redirected.structuredContent.httpStatus, 302);
  assert.deepEqual(requests.map(({ url }) => url.pathname), ["/api/v1/providers"]);
  const timeout = await call(client, "check_backend_health");
  assert.equal(timeout.structuredContent.status, "UNREACHABLE");
  assert.match(timeout.structuredContent.message, /timeout/);
});

test("backend configuration accepts HTTPS and local development origins", () => {
  assert.equal(backendOrigin(), "https://lenny.tera.et");
  assert.equal(backendOrigin("http://localhost:10000/"), "http://localhost:10000");
  assert.equal(backendOrigin("http://backend:10000", true), "http://backend:10000");
  assert.throws(() => backendOrigin("http://backend:10000"), /LENNY_API_URL/);
  for (const invalid of ["http://example.com", "https://name:secret@example.com", "https://example.com/api", "https://example.com/?x=y", "file:///etc"]) {
    assert.throws(() => backendOrigin(invalid), /LENNY_API_URL/);
  }
});

test("retryable HTTP outages get one retry, while health reports the first status", async (t) => {
  let searches = 0;
  const { origin, requests } = await fixture(t, {
    "/api/v1/providers": (res) => {
      searches++;
      res.writeHead(searches === 1 ? 503 : 200, { "Content-Type": "application/json" });
      res.end(JSON.stringify(searches === 1 ? { status: "DOWN" } : page));
    },
    "/api/v1/health": (res) => res.writeHead(503, { "Content-Type": "text/html" }).end("<html>down</html>"),
  });
  const client = await connect(t, origin);
  assert.equal((await call(client, "search_providers")).structuredContent.items[0].providerId, providerId);
  const health = (await call(client, "check_backend_health")).structuredContent;
  assert.equal(health.status, "DOWN");
  assert.equal(health.httpStatus, 503);
  assert.deepEqual(requests.map(({ url }) => url.pathname), ["/api/v1/providers", "/api/v1/providers", "/api/v1/health"]);
});

test("Streamable HTTP supports independent clients, protocol checks, and bounded input", async (t) => {
  const { origin, requests } = await fixture(t);
  const app = createHttpApp({ origin });
  await new Promise((resolve) => app.listen(0, "127.0.0.1", resolve));
  t.after(async () => {
    const closing = new Promise((resolve) => app.close(resolve));
    app.closeAllConnections();
    await closing;
  });
  const endpoint = new URL("http://127.0.0.1:" + app.address().port + "/mcp");
  const clients = ["one", "two"].map((name) => new Client({ name, version: "1.0.0" }));
  t.after(() => Promise.all(clients.map((client) => client.close())));
  await Promise.all(clients.map((client) => client.connect(new StreamableHTTPClientTransport(endpoint))));
  const results = await Promise.all([call(clients[0], "list_categories"), call(clients[1], "check_backend_health")]);
  assert.equal(results[0].structuredContent.categories[0].id, categoryId);
  assert.equal(results[1].structuredContent.status, "UP");
  assert.equal((await clients[0].listTools()).tools.length, 4);
  assert.equal((await clients[1].listTools()).tools.length, 4);

  const jsonHeaders = { "Content-Type": "application/json", Accept: "application/json, text/event-stream" };
  for (const [headers, body, status] of [
    [{ ...jsonHeaders, Origin: "https://example.test" }, "{}", 403],
    [{ ...jsonHeaders, "Content-Type": "text/plain" }, "{}", 415],
    [jsonHeaders, "{", 400],
    [jsonHeaders, " ".repeat(64 * 1024 + 1), 413],
    [{ ...jsonHeaders, "MCP-Protocol-Version": "invalid" }, '{"jsonrpc":"2.0","id":1,"method":"tools/list"}', 400],
  ]) {
    const response = await fetch(endpoint, { method: "POST", headers, body });
    await response.body?.cancel();
    assert.equal(response.status, status);
  }
  const response = await fetch(endpoint);
  assert.equal(response.status, 405);
  await response.body?.cancel();
  assert.deepEqual(requests.map(({ url }) => url.pathname).sort(), ["/api/v1/categories", "/api/v1/health"]);
});
