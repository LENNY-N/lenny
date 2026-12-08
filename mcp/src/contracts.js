import { z } from "zod";
import { LennyError } from "./backend.js";

const customerBooking = "/api/v1/customers/me/bookings/{bookingId}";
const providerBooking = "/api/v1/providers/me/bookings/{bookingId}";
const customerProfile = "/api/v1/customers/me/profile";
const providerProfile = "/api/v1/providers/me/profile";
const topics = {
  provider_search: [["get", "/api/v1/providers"], ["get", "/api/v1/providers/{providerId}"]],
  categories: [["get", "/api/v1/categories"], ["get", "/api/v1/categories/{categoryId}"], ["get", "/api/v1/districts"]],
  backend_health: [["get", "/api/v1/health"]],
  recurring_bookings: [
    ["post", "/api/v1/providers/me/requests/{requestId}/proposals"],
    ["get", "/api/v1/customers/me/requests/{requestId}/proposals"],
    ["post", "/api/v1/customers/me/proposals/{proposalId}/accept"],
    ["get", customerBooking],
    ["get", providerBooking],
  ],
  rescheduling: [customerBooking, providerBooking].flatMap((path) => [
    ["get", path],
    ["post", path + "/reschedule"],
    ["post", path + "/reschedule/{rescheduleId}/respond"],
  ]),
  onboarding: [
    ["put", customerProfile], ["get", customerProfile], ["get", "/api/v1/customers/me/onboarding"],
    ["put", providerProfile], ["get", providerProfile], ["get", "/api/v1/providers/me/onboarding"],
  ],
  provider_verification: [
    ["get", "/api/v1/providers/me/verification"],
    ["post", "/api/v1/providers/me/verification/submissions"],
    ["post", "/api/v1/providers/me/previous-work"],
    ["get", "/api/v1/admin/verifications/{verificationId}"],
  ],
};

export const contractInput = z.strictObject({
  topic: z.enum(Object.keys(topics)).describe("The Lenny workflow to inspect."),
});

const field = z.object({
  name: z.string(),
  required: z.boolean(),
  type: z.string(),
  format: z.string().optional(),
  description: z.string().optional(),
  values: z.array(z.string()).optional(),
  itemsType: z.string().optional(),
});

const schemaResult = z.object({
  type: z.string(),
  fields: z.array(field),
});

export const contractResult = z.object({
  topic: z.string(),
  source: z.string(),
  operations: z.array(z.object({
    method: z.string(),
    path: z.string(),
    summary: z.string().optional(),
    description: z.string().optional(),
    authentication: z.enum(["bearer", "public", "see_openapi"]),
    parameters: z.array(field.extend({ in: z.string() })),
    request: z.array(schemaResult.extend({ contentType: z.string() })),
    response: z.array(schemaResult.extend({ status: z.string(), contentType: z.string() })),
  })),
  unavailable: z.array(z.object({ method: z.string(), path: z.string() })),
});

function localSchema(spec, schema) {
  const name = /^#\/components\/schemas\/([A-Za-z0-9_.-]+)$/.exec(schema?.$ref)?.[1];
  return name ? spec.components?.schemas?.[name] ?? {} : schema ?? {};
}

function schemaType(schema) {
  if (schema?.$ref) return schema.$ref.split("/").at(-1);
  if (Array.isArray(schema?.type)) return schema.type.join(" | ");
  return schema?.type ?? (schema?.properties ? "object" : "unspecified");
}

function describeField(spec, name, schema, required, description) {
  const resolved = localSchema(spec, schema);
  return {
    name,
    required,
    type: schemaType(schema),
    format: resolved.format,
    description: description ?? schema?.description ?? resolved.description,
    values: resolved.enum?.filter((value) => typeof value === "string"),
    itemsType: resolved.items ? schemaType(resolved.items) : undefined,
  };
}

function summarizeSchema(spec, schema) {
  const resolved = localSchema(spec, schema);
  const fieldsSource = resolved.type === "array" ? localSchema(spec, resolved.items) : resolved;
  return {
    type: resolved.type === "array" ? "array of " + schemaType(resolved.items) : schemaType(schema),
    fields: Object.entries(fieldsSource.properties ?? {}).map(([name, property]) =>
      describeField(spec, name, property, fieldsSource.required?.includes(name) ?? false)),
  };
}

function authenticationFor(spec, operation) {
  const requirements = operation.security ?? spec.security ?? [];
  if (!requirements.length || requirements.some((requirement) => Object.keys(requirement).length === 0)) return "public";
  const schemes = spec.components?.securitySchemes;
  return requirements.some((requirement) =>
    Object.keys(requirement).some((name) => schemes?.[name]?.scheme?.toLowerCase() === "bearer"))
    ? "bearer" : "see_openapi";
}

export function describeContract(spec, topic, origin) {
  if (typeof spec?.openapi !== "string" || !spec.paths || Array.isArray(spec.paths) || typeof spec.paths !== "object") {
    throw new LennyError("INVALID_RESPONSE", "Lenny did not return a usable OpenAPI document.");
  }
  const operations = [];
  const unavailable = [];
  for (const [verb, path] of topics[topic]) {
    const route = spec.paths[path];
    const operation = route?.[verb];
    const method = verb.toUpperCase();
    if (!operation) {
      unavailable.push({ method, path });
      continue;
    }
    const request = Object.entries(operation.requestBody?.content ?? {})
      .map(([contentType, media]) => ({ contentType, ...summarizeSchema(spec, media.schema) }));
    const response = Object.entries(operation.responses ?? {})
      .filter(([status]) => /^2[0-9X]{2}$/.test(status))
      .flatMap(([status, detail]) => Object.entries(detail.content ?? {}).map(([contentType, media]) =>
        ({ status, contentType, ...summarizeSchema(spec, media.schema) })));
    const parameters = new Map();
    for (const parameter of [...(route.parameters ?? []), ...(operation.parameters ?? [])]) {
      if (parameter.name && parameter.in) parameters.set(parameter.in + ":" + parameter.name, parameter);
    }
    operations.push({
      method,
      path,
      summary: operation.summary,
      description: operation.description,
      authentication: authenticationFor(spec, operation),
      parameters: [...parameters.values()].map((parameter) => ({
        ...describeField(spec, parameter.name, parameter.schema, Boolean(parameter.required), parameter.description),
        in: parameter.in,
      })),
      request,
      response,
    });
  }
  return { topic, source: origin + "/v3/api-docs", operations, unavailable };
}
