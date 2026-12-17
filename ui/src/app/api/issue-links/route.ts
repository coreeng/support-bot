import { NextRequest } from "next/server";
import { backendFetch, errorResponse, unauthorizedResponse } from "../_lib/backend-fetch";

interface BackendLinkedIssue {
  url: string;
  label: string;
  lastLinkedAt: string;
  tickets: { id: number; status: string; team: string | null; linkedAt: string; escalatedTo: string[] }[];
}

export async function GET(request: NextRequest) {
  const params = new URLSearchParams();
  const dateFrom = request.nextUrl.searchParams.get("dateFrom");
  const dateTo = request.nextUrl.searchParams.get("dateTo");
  if (dateFrom) params.append("dateFrom", dateFrom);
  if (dateTo) params.append("dateTo", dateTo);

  const response = await backendFetch(request, `/issue-links?${params}`);
  if (!response) return unauthorizedResponse();

  if (!response.ok) {
    return errorResponse(`Backend error: ${response.status}`, response.status);
  }

  const data = (await response.json()) as BackendLinkedIssue[];
  return Response.json(data.map((issue) => ({ ...issue, tickets: issue.tickets.map((t) => ({ ...t, id: String(t.id) })) })));
}
