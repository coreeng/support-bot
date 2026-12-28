import { NextRequest } from "next/server";
import { backendErrorResponse } from "../../_lib/backend-error";
import { backendFetch, unauthorizedResponse } from "../../_lib/backend-fetch";
import { validateCsrfToken } from "../../_lib/csrf";

export async function GET(request: NextRequest) {
  const csrfError = validateCsrfToken(request);
  if (csrfError) return csrfError;

  const response = await backendFetch(request, "/documentation-analysis/prompts");
  if (!response) return unauthorizedResponse();

  if (!response.ok) {
    return backendErrorResponse(response);
  }

  return Response.json(await response.json());
}
