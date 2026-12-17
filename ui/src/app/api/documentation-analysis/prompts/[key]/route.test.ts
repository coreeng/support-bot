import type { NextRequest } from "next/server";
import { backendFetch } from "../../../_lib/backend-fetch";
import { PUT } from "./route";

// backend-error is deliberately left unmocked so this test pins the exact body shape
// useSaveDocAnalysisPrompt parses, including the forwarded backend `code` and `detail`.
jest.mock("../../../_lib/backend-fetch", () => ({
  backendFetch: jest.fn(),
  errorResponse: (message: string, status = 500) => ({ status, json: async () => ({ error: message }) }),
  unauthorizedResponse: () => ({ status: 401, json: async () => ({ error: "Unauthorized" }) }),
}));

const mockBackendFetch = backendFetch as jest.MockedFunction<typeof backendFetch>;

const originalResponse = global.Response;
beforeAll(() => {
  global.Response = {
    json: (data: unknown, init?: { status?: number }) => ({ status: init?.status ?? 200, json: async () => data }),
  } as unknown as typeof Response;
});
afterAll(() => {
  global.Response = originalResponse;
});

const NOT_JSON = Symbol("not JSON");

function makeRequest({
  body = { version: 4, content: "Classify." },
  csrfHeader = "csrf-token",
}: { body?: unknown; csrfHeader?: string | null } = {}) {
  return {
    headers: { get: (name: string) => (name === "X-CSRF-Token" ? csrfHeader : null) },
    cookies: { get: (name: string) => (name === "authjs.csrf-token" ? { value: "csrf-token|hash" } : undefined) },
    json: async () => {
      if (body === NOT_JSON) throw new SyntaxError("not JSON");
      return body;
    },
  } as unknown as NextRequest;
}

const forKey = (key: string) => ({ params: Promise.resolve({ key }) });

describe("documentation analysis prompt save BFF route", () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it("forwards the version and text to the backend and returns the saved prompt", async () => {
    const saved = { key: "documentation_classification", version: 5, content: "Classify." };
    mockBackendFetch.mockResolvedValue({ ok: true, json: async () => saved } as Response);
    const request = makeRequest({ body: { version: 4, content: "Classify.", other: "x" } });

    const response = await PUT(request, forKey("documentation_classification"));

    expect(mockBackendFetch).toHaveBeenCalledWith(
      request,
      "/documentation-analysis/prompts/documentation_classification",
      { method: "PUT", body: JSON.stringify({ version: 4, content: "Classify." }) },
      "/documentation-analysis/prompts/[key]"
    );
    await expect(response.json()).resolves.toEqual(saved);
  });

  it("keeps a key from reaching another backend path", async () => {
    mockBackendFetch.mockResolvedValue({ ok: false, status: 404, json: async () => ({}) } as unknown as Response);

    await PUT(makeRequest(), forKey("../../analysis/run?days=365"));

    expect(mockBackendFetch.mock.calls[0][1]).toBe("/documentation-analysis/prompts/..%2F..%2Fanalysis%2Frun%3Fdays%3D365");
  });

  it.each([
    [null, "Missing CSRF token"],
    ["other-token", "Invalid CSRF token"],
  ])("returns 403 without contacting the backend when the CSRF header is %p", async (csrfHeader, error) => {
    const response = await PUT(makeRequest({ csrfHeader }), forKey("documentation_classification"));

    expect(response.status).toBe(403);
    await expect(response.json()).resolves.toEqual({ error });
    expect(mockBackendFetch).not.toHaveBeenCalled();
  });

  it("returns 400 without contacting the backend when the body is not JSON", async () => {
    const response = await PUT(makeRequest({ body: NOT_JSON }), forKey("documentation_classification"));

    expect(response.status).toBe(400);
    await expect(response.json()).resolves.toEqual({ error: "Invalid request body" });
    expect(mockBackendFetch).not.toHaveBeenCalled();
  });

  it("forwards the reason a prompt was refused, as the dialog shows it", async () => {
    mockBackendFetch.mockResolvedValue({
      ok: false,
      status: 400,
      json: async () => ({ code: "DOCUMENTATION_ANALYSIS_PROMPT_INVALID", detail: "The prompt must not be empty." }),
    } as unknown as Response);

    const response = await PUT(makeRequest({ body: { version: 4, content: " " } }), forKey("documentation_classification"));

    expect(response.status).toBe(400);
    await expect(response.json()).resolves.toEqual({
      error: "Backend error: 400",
      code: "DOCUMENTATION_ANALYSIS_PROMPT_INVALID",
      detail: "The prompt must not be empty.",
    });
  });

  it("forwards a conflict so the dialog can offer the latest version", async () => {
    mockBackendFetch.mockResolvedValue({
      ok: false,
      status: 409,
      json: async () => ({ code: "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT" }),
    } as unknown as Response);

    const response = await PUT(makeRequest(), forKey("documentation_classification"));

    expect(response.status).toBe(409);
    await expect(response.json()).resolves.toMatchObject({ code: "DOCUMENTATION_ANALYSIS_PROMPT_CONFLICT" });
  });

  it("returns 401 when there is no session token", async () => {
    mockBackendFetch.mockResolvedValue(null);

    const response = await PUT(makeRequest(), forKey("documentation_classification"));

    expect(response.status).toBe(401);
  });
});
