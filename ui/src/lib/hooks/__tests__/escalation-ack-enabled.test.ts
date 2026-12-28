import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { renderHook, waitFor } from "@testing-library/react";
import { createElement, type ReactNode } from "react";
import { useEscalationAckEnabled } from "../index";

const originalFetch = global.fetch;

afterEach(() => {
  global.fetch = originalFetch;
});

const wrapper = ({ children }: { children: ReactNode }) =>
  createElement(QueryClientProvider, { client: new QueryClient({ defaultOptions: { queries: { retry: false } } }) }, children);

describe("useEscalationAckEnabled", () => {
  it.each([true, false])("returns the setting from the dashboard API: %s", async (enabled) => {
    const fetchMock = jest.fn().mockResolvedValue({ ok: true, status: 200, json: async () => ({ enabled }) });
    global.fetch = fetchMock as unknown as typeof fetch;

    const { result } = renderHook(() => useEscalationAckEnabled(), { wrapper });

    await waitFor(() => expect(result.current.data).toBe(enabled));
    expect(String(fetchMock.mock.calls[0][0])).toBe("/api/dashboard/escalation-ack-enabled");
  });

  it("does not ask while it is disabled", () => {
    const fetchMock = jest.fn();
    global.fetch = fetchMock as unknown as typeof fetch;

    renderHook(() => useEscalationAckEnabled(false), { wrapper });

    expect(fetchMock).not.toHaveBeenCalled();
  });
});
