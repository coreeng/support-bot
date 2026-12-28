import type { NextRequest } from "next/server";
import { backendFetch } from "../../_lib/backend-fetch";
import { GET } from "./route";

// backend-error is deliberately left unmocked so this test pins the exact body shape
// useDocAnalysisPrompts parses, including the forwarded backend `code`.
jest.mock("../../_lib/backend-fetch", () => ({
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

function makeRequest({ csrfHeader = "csrf-token" }: { csrfHeader?: string | null } = {}): NextRequest {
  return {
    headers: { get: (name: string) => (name === "X-CSRF-Token" ? csrfHeader : null) },
    cookies: { get: (name: string) => (name === "authjs.csrf-token" ? { value: "csrf-token|hash" } : undefined) },
  } as unknown as NextRequest;
}

describe("documentation analysis prompts BFF route", () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it("forwards to the backend prompts endpoint and returns its payload", async () => {
    const payload = {
      prompts: [{ key: "documentation_classification", version: 4, content: "Classify." }],
      maxCharacters: 20000,
      maxSavesPerDay: 5,
    };
    mockBackendFetch.mockResolvedValue({ ok: true, json: async () => payload } as Response);
    const request = makeRequest();

    const response = await GET(request);

    expect(mockBackendFetch).toHaveBeenCalledWith(request, "/documentation-analysis/prompts");
    await expect(response.json()).resolves.toEqual(payload);
  });

  it.each([
    [null, "Missing CSRF token"],
    ["other-token", "Invalid CSRF token"],
  ])("returns 403 without contacting the backend when the CSRF header is %p", async (csrfHeader, error) => {
    const response = await GET(makeRequest({ csrfHeader }));

    expect(response.status).toBe(403);
    await expect(response.json()).resolves.toEqual({ error });
    expect(mockBackendFetch).not.toHaveBeenCalled();
  });

  it("forwards the backend error code so the dialog can tell failures apart", async () => {
    mockBackendFetch.mockResolvedValue({
      ok: false,
      status: 500,
      json: async () => ({ code: "ANALYSIS_PROMPT_LOAD_FAILED", detail: "Analysis prompt is unavailable." }),
    } as unknown as Response);

    const response = await GET(makeRequest());

    expect(response.status).toBe(500);
    await expect(response.json()).resolves.toEqual({ error: "Backend error: 500", code: "ANALYSIS_PROMPT_LOAD_FAILED" });
  });

  it("returns 401 when there is no session token", async () => {
    mockBackendFetch.mockResolvedValue(null);

    const response = await GET(makeRequest());

    expect(response.status).toBe(401);
  });
});
