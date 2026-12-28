import type { NextRequest } from "next/server";
import { backendFetch } from "../../_lib/backend-fetch";
import { GET } from "./route";

jest.mock("../../_lib/backend-fetch", () => ({
  backendFetch: jest.fn(),
  errorResponse: (message: string, status = 500) => ({ status, json: async () => ({ error: message }) }),
  unauthorizedResponse: () => ({ status: 401, json: async () => ({ error: "Unauthorized" }) }),
}));

const mockBackendFetch = backendFetch as jest.MockedFunction<typeof backendFetch>;

// jsdom has no global Response; provide the static json() the route uses, honouring init.status.
const originalResponse = global.Response;
beforeAll(() => {
  global.Response = {
    json: (data: unknown, init?: { status?: number }) => ({ status: init?.status ?? 200, json: async () => data }),
  } as unknown as typeof Response;
});
afterAll(() => {
  global.Response = originalResponse;
});

describe("dashboard BFF route", () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it("passes the authenticated request to the backend without making a UI role decision", async () => {
    mockBackendFetch.mockResolvedValue({ ok: false, status: 403 } as Response);
    const request = {
      nextUrl: new URL("http://localhost/api/dashboard/unattended-queries-count"),
    } as unknown as NextRequest;

    const response = await GET(request, { params: Promise.resolve({ endpoint: "unattended-queries-count" }) });

    expect(mockBackendFetch).toHaveBeenCalledWith(request, "/dashboard/unattended-queries-count");
    expect(response.status).toBe(403);
    await expect(response.json()).resolves.toEqual({ error: "Backend error: 403" });
  });

  it("forwards the escalation team to the new escalation endpoints", async () => {
    mockBackendFetch.mockResolvedValue({ ok: false, status: 400 } as Response);
    const request = {
      nextUrl: new URL("http://localhost/api/dashboard/escalation-ack-percentiles?dateFrom=2024-01-01&escalationTeam=team-a&other=x"),
    } as unknown as NextRequest;

    await GET(request, { params: Promise.resolve({ endpoint: "escalation-ack-percentiles" }) });

    expect(mockBackendFetch).toHaveBeenCalledWith(
      request,
      "/dashboard/escalation-ack-percentiles?dateFrom=2024-01-01&escalationTeam=team-a"
    );
  });

  it("passes on whether escalation acknowledgements are captured", async () => {
    mockBackendFetch.mockResolvedValue({ ok: true, status: 200, json: async () => ({ enabled: true }) } as Response);
    const request = {
      nextUrl: new URL("http://localhost/api/dashboard/escalation-ack-enabled"),
    } as unknown as NextRequest;

    const response = await GET(request, { params: Promise.resolve({ endpoint: "escalation-ack-enabled" }) });

    expect(mockBackendFetch).toHaveBeenCalledWith(request, "/dashboard/escalation-ack-enabled");
    expect(response.status).toBe(200);
    await expect(response.json()).resolves.toEqual({ enabled: true });
  });

  it("returns 401 when the authenticated backend fetch has no session token", async () => {
    mockBackendFetch.mockResolvedValue(null);
    const request = {
      nextUrl: new URL("http://localhost/api/dashboard/unattended-queries-count"),
    } as unknown as NextRequest;

    const response = await GET(request, { params: Promise.resolve({ endpoint: "unattended-queries-count" }) });

    expect(response.status).toBe(401);
  });
});
