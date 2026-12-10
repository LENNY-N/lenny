# Lenny MCP

Use Lenny's public marketplace data and live API contract from an MCP-capable assistant. Connect locally over stdio or use the authenticated [Hetzner endpoint](https://lenny.tera.et/api/v1/mcp).

## Run the demo

Use Node.js 22 or newer and run these commands from the `mcp` directory.

```sh
npm ci
npm test
npm run demo
```

The demo connects through an MCP client, discovers all four tools, checks live backend health, reads the bilingual catalog, searches providers, and inspects the recurring booking contract. Provider results reflect current marketplace availability. An empty search is a valid result.

If your installed Node.js is older, run the demo and tests with Node 22 through npm.

```sh
npm exec --yes --package=node@22 -- node scripts/demo.js
npm exec --yes --package=node@22 -- node --test test/mcp.test.js
```

## Connect an MCP client

Configure a local stdio server. Use an absolute path to `src/index.js` and a Node 22 or newer executable.

```json
{
  "mcpServers": {
    "lenny": {
      "command": "node",
      "args": ["C:/Users/yonim/Lenny/mcp/src/index.js"]
    }
  }
}
```

Set `LENNY_API_URL` in the client's server environment to target another HTTPS backend origin or an HTTP loopback instance such as `http://localhost:10000`. The server starts with the production URL by default. Tool calls go to fixed API paths at that origin. Error and startup messages use stderr or MCP error responses so stdout stays available for the protocol.

## Hosted demo

For Gemini Web's sign-in and consent flow, see [OAuth setup](OAUTH.md).
The token-based connection below remains available for existing demo clients.

Connect an MCP client using Streamable HTTP and set its `Authorization` header to `Bearer <demo token>`. The token is specific to the read-only MCP and is stored in the GitHub Actions secret `LENNY_MCP_TOKEN`. Share it using the team's private credential store. On an authorized machine, save it as `LENNY_MCP_TOKEN=...` in the ignored `mcp/.env` and run:

```powershell
$env:LENNY_MCP_URL = 'https://lenny.tera.et/api/v1/mcp'
node --env-file=.env scripts/demo.js
```

The hosted demo checks rejected credentials and origins before exercising the live tools. The public route validates the credential, then forwards the MCP protocol request to a private Compose service. The service uses the backend on the internal Docker network. To rotate access, replace the Actions secret and redeploy.

## Tools

| Tool | Use |
| --- | --- |
| `list_categories` | Read the English and Amharic category tree, including canonical IDs and subcategories. |
| `search_providers` | Search approved providers by category ID, district, English or Amharic text, rating, experience, or a requested slot. To use Lenny's recommendation ranking, pass `sort: "recommended"`, a category ID, and a service area. `budgetMax` is optional and expressed in ETB. |
| `check_backend_health` | Check liveness and report the HTTP status. Use this to see whether the configured backend responds. |
| `get_api_contract` | Inspect documented parameters, requests, success responses, and auth for `provider_search`, `categories`, `backend_health`, `recurring_bookings`, `rescheduling`, `onboarding`, or `provider_verification`. |

For slot searches, pass `requestedDate` in `YYYY-MM-DD`, plus `startTime` and `endTime` in `HH:mm` Addis Ababa time. Lenny checks availability again when confirming a booking. The MCP server returns selected public provider fields. Contract lookup reads the public Swagger document, including descriptions of authenticated workflows.

## Demo prompts

- “Find approved cleaning providers who cover Bole. Explain how to interpret the recommendation score and availability.”
- “List the tutoring subcategories in English and Amharic.”
- “Show me the live request fields needed to submit and accept a recurring booking.”
- “Check whether the Lenny backend is up and show the customer and provider rescheduling endpoints.”

## Verification

The automated suite exercises MCP discovery, a real stdio process, concurrent HTTP clients, bilingual payloads, provider filters and paging, public response fields, OpenAPI schema lookup, invalid inputs, bounded retries, redirects, and timeouts. It runs against a local HTTP fixture. Run `npm run demo` separately for the live backend check.
