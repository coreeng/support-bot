import type { NextRequest } from "next/server";
import { backendFetch } from "../../_lib/backend-fetch";
import { GET } from "../route";

jest.mock("../../_lib/backend-fetch", () => ({
  backendFetch: jest.fn(),
  unauthorizedResponse: jest.fn(() => Response.json({ error: "Unauthorized" }, { status: 401 })),
  errorResponse: jest.fn((message: string, status: number) => Response.json({ error: message }, { status })),
}));

const mockBackendFetch = backendFetch as jest.MockedFunction<typeof backendFetch>;

// jsdom has no fetch Response; same stand-in as the other proxy route tests
class TestResponse {
  body: string | null;
  status: number;
  ok: boolean;

  constructor(body: string | null, init: { status?: number } = {}) {
    this.body = body;
    this.status = init.status ?? 200;
    this.ok = this.status >= 200 && this.status < 300;
  }

  static json(value: unknown, init: { status?: number } = {}) {
    return new TestResponse(JSON.stringify(value), init);
  }

  async json() {
    return JSON.parse(this.body ?? "null");
  }
}

global.Response = TestResponse as unknown as typeof Response;

function request(url: string) {
  return { nextUrl: new URL(url) } as NextRequest;
}

describe("GET /api/issue-links", () => {
  beforeEach(() => jest.clearAllMocks());

  it("passes the dates on and returns ticket ids as strings", async () => {
    mockBackendFetch.mockResolvedValue(
      Response.json([
        {
          url: "https://github.com/org/repo/issues/1",
          label: "org/repo#1",
          lastLinkedAt: "2026-01-03T09:00:00Z",
          tickets: [{ id: 7, status: "closed", team: "team-a", linkedAt: "2026-01-03T09:00:00Z", escalatedTo: ["platform"] }],
        },
      ])
    );

    const res = await GET(request("http://localhost/api/issue-links?dateFrom=2026-01-01&dateTo=2026-01-07"));

    expect(mockBackendFetch).toHaveBeenCalledWith(expect.anything(), "/issue-links?dateFrom=2026-01-01&dateTo=2026-01-07");
    expect(res.status).toBe(200);
    expect(await res.json()).toEqual([
      {
        url: "https://github.com/org/repo/issues/1",
        label: "org/repo#1",
        lastLinkedAt: "2026-01-03T09:00:00Z",
        tickets: [{ id: "7", status: "closed", team: "team-a", linkedAt: "2026-01-03T09:00:00Z", escalatedTo: ["platform"] }],
      },
    ]);
  });

  it("passes on only the date parameters", async () => {
    mockBackendFetch.mockResolvedValue(Response.json([]));

    await GET(request("http://localhost/api/issue-links?dateFrom=2026-01-01&other=x"));

    expect(mockBackendFetch).toHaveBeenCalledWith(expect.anything(), "/issue-links?dateFrom=2026-01-01");
  });

  it("is unauthorised without a session", async () => {
    mockBackendFetch.mockResolvedValue(null);

    const res = await GET(request("http://localhost/api/issue-links"));

    expect(res.status).toBe(401);
  });

  it("passes a backend error status through", async () => {
    mockBackendFetch.mockResolvedValue(Response.json({ error: "bad range" }, { status: 400 }));

    const res = await GET(request("http://localhost/api/issue-links?dateFrom=2024-01-01&dateTo=2026-01-07"));

    expect(res.status).toBe(400);
  });
});
