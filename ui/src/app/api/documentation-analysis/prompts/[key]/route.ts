import { NextRequest } from "next/server";
import { backendErrorResponse } from "../../../_lib/backend-error";
import { backendFetch, errorResponse, unauthorizedResponse } from "../../../_lib/backend-fetch";
import { validateCsrfToken } from "../../../_lib/csrf";

export async function PUT(request: NextRequest, { params }: { params: Promise<{ key: string }> }) {
  const csrfError = validateCsrfToken(request);
  if (csrfError) return csrfError;

  const { key } = await params;
  let body: { version?: unknown; content?: unknown };
  try {
    body = await request.json();
  } catch {
    return errorResponse("Invalid request body", 400);
  }

  const response = await backendFetch(
    request,
    `/documentation-analysis/prompts/${encodeURIComponent(key)}`,
    { method: "PUT", body: JSON.stringify({ version: body?.version, content: body?.content }) },
    "/documentation-analysis/prompts/[key]"
  );
  if (!response) return unauthorizedResponse();

  if (!response.ok) {
    // The invalid-prompt problem's detail is written for people, so the dialog shows it.
    return backendErrorResponse(response, { forwardDetail: true });
  }

  return Response.json(await response.json());
}
