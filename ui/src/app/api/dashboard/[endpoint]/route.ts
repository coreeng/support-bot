import type { NextRequest } from "next/server";
import { backendFetch, errorResponse, unauthorizedResponse } from "../../_lib/backend-fetch";

const FORWARDED_QUERY_PARAMS = ["dateFrom", "dateTo", "allTime", "granularity", "escalationTeam"] as const;

// All valid dashboard endpoints that map to /dashboard/* on the backend
const VALID_ENDPOINTS = new Set([
  "first-response-distribution",
  "first-response-percentiles",
  "unattended-queries-count",
  "resolution-percentiles",
  "resolution-duration-distribution",
  "resolution-times-by-week",
  "unresolved-ticket-ages",
  "incoming-vs-resolved-rate",
  "escalation-rate",
  "resolution-escalated-vs-not",
  "escalation-team-scorecard",
  "escalation-topics",
  "time-before-escalation",
  "escalation-ack-enabled",
  "escalation-ack-percentiles",
  "escalation-rate-by-team",
  "weekly-ticket-counts",
  "weekly-comparison",
  "top-escalated-tags-this-week",
  "resolution-time-by-tag",
]);

export async function GET(request: NextRequest, { params }: { params: Promise<{ endpoint: string }> }) {
  const { endpoint } = await params;

  if (!VALID_ENDPOINTS.has(endpoint)) {
    return errorResponse("Unknown endpoint", 404);
  }

  const searchParams = request.nextUrl.searchParams;

  // Build query params for backend
  const backendParams = new URLSearchParams();

  for (const key of FORWARDED_QUERY_PARAMS) {
    const value = searchParams.get(key);
    if (value) {
      backendParams.append(key, value);
    }
  }

  for (const team of searchParams.getAll("teams")) {
    backendParams.append("teams", team);
  }

  const queryString = backendParams.toString();
  const backendPath = `/dashboard/${endpoint}${queryString ? `?${queryString}` : ""}`;

  const response = await backendFetch(request, backendPath);
  if (!response) return unauthorizedResponse();

  if (!response.ok) {
    return errorResponse(`Backend error: ${response.status}`, response.status);
  }

  const data = await response.json();
  return Response.json(data);
}
