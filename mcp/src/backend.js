const DEFAULT_ORIGIN = "https://lenny.tera.et";
const MAX_RESPONSE_BYTES = 4 * 1024 * 1024;

export class LennyError extends Error {
  constructor(code, message, httpStatus = null) {
    super(message);
    this.code = code;
    this.httpStatus = httpStatus;
  }
}

export function backendOrigin(value = DEFAULT_ORIGIN, allowComposeBackend = false) {
  let url;
  try {
    url = new URL(value);
  } catch {
    throw new Error("LENNY_API_URL must be a valid backend origin.");
  }
  const loopback = ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname);
  const composeBackend = allowComposeBackend && url.host === "backend:10000";
  const validTransport = url.protocol === "https:" || (url.protocol === "http:" && (loopback || composeBackend));
  if (!validTransport || url.pathname !== "/" || url.search || url.hash || url.username || url.password) {
    throw new Error("LENNY_API_URL must be an HTTPS origin or an HTTP loopback origin, without credentials or a path.");
  }
  return url.origin;
}

async function readJson(response) {
  if (!response.headers.get("content-type")?.toLowerCase().includes("json") || !response.body) {
    await response.body?.cancel();
    throw new LennyError("INVALID_RESPONSE", "Lenny returned a response that was not JSON.", response.status);
  }
  if (Number(response.headers.get("content-length")) > MAX_RESPONSE_BYTES) {
    await response.body.cancel();
    throw new LennyError("INVALID_RESPONSE", "Lenny returned a response larger than the client limit.", response.status);
  }
  // Apply the limit to the decoded stream too. HTTP compression can hide its actual size.
  const reader = response.body.getReader();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let bytes = 0;
  let json = "";
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      bytes += value.byteLength;
      if (bytes > MAX_RESPONSE_BYTES) {
        throw new LennyError("INVALID_RESPONSE", "Lenny returned a response larger than the client limit.", response.status);
      }
      json += decoder.decode(value, { stream: true });
    }
    return JSON.parse(json + decoder.decode());
  } catch (error) {
    await reader.cancel().catch(() => {});
    if (error instanceof SyntaxError || error instanceof TypeError) {
      throw new LennyError("INVALID_RESPONSE", "Lenny returned invalid JSON.", response.status);
    }
    throw error;
  } finally {
    reader.releaseLock();
  }
}

export function createLennyClient({ origin, timeoutMs = 8000, allowComposeBackend = false } = {}) {
  const base = backendOrigin(origin, allowComposeBackend);

  async function get(path, params = {}, { signal, acceptStatus } = {}) {
    const url = new URL(path, base);
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined) url.searchParams.set(key, String(value));
    }
    const deadline = AbortSignal.timeout(timeoutMs);
    const requestSignal = signal ? AbortSignal.any([deadline, signal]) : deadline;
    const fetchOnce = () => fetch(url, {
      method: "GET",
      headers: { Accept: "application/json" },
      redirect: "manual",
      signal: requestSignal,
    });
    try {
      let response = await fetchOnce();
      if (acceptStatus === undefined && [502, 503, 504].includes(response.status)) {
        await response.body?.cancel();
        response = await fetchOnce();
      }
      if (!response.ok && response.status !== acceptStatus) {
        await response.body?.cancel();
        const code = response.status === 429 ? "RATE_LIMITED" : "HTTP_ERROR";
        throw new LennyError(code, "Lenny returned HTTP " + response.status + ".", response.status);
      }
      return { status: response.status, body: await readJson(response) };
    } catch (error) {
      if (signal?.aborted) throw new LennyError("CANCELLED", "The MCP client cancelled the request.");
      if (deadline.aborted) throw new LennyError("TIMEOUT", "Lenny did not respond before the timeout.");
      if (error instanceof LennyError) throw error;
      throw new LennyError("UNREACHABLE", "The Lenny backend could not be reached.");
    }
  }

  return {
    origin: base,
    categories: (signal) => get("/api/v1/categories", {}, { signal }),
    providers: (params, signal) => get("/api/v1/providers", params, { signal }),
    health: (signal) => get("/api/v1/health", {}, { signal, acceptStatus: 503 }),
    openApi: (signal) => get("/v3/api-docs", {}, { signal }),
  };
}
