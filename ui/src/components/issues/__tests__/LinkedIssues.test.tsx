import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, within } from "@testing-library/react";
import * as hooks from "../../../lib/hooks";
import type { LinkedIssue } from "../../../lib/types";
import LinkedIssues from "../LinkedIssues";

jest.mock("../../../lib/hooks");
jest.mock("../../tickets/EditTicketModal", () => ({
  __esModule: true,
  default: ({ ticketId, open, onSuccess }: { ticketId: string | null; open: boolean; onSuccess?: () => void }) =>
    open ? (
      <div data-testid="ticket-modal">
        Ticket {ticketId}
        <button onClick={onSuccess}>Save ticket</button>
      </div>
    ) : null,
}));

const mockUseTenantTeams = hooks.useTenantTeams as jest.MockedFunction<typeof hooks.useTenantTeams>;
const mockUseEscalationTeams = hooks.useEscalationTeams as jest.MockedFunction<typeof hooks.useEscalationTeams>;

const issues: LinkedIssue[] = [
  {
    url: "https://example.com/browse/KEY-2",
    label: "KEY-2",
    lastLinkedAt: "2026-01-05T10:00:00Z",
    tickets: [{ id: "7", status: "opened", team: null, linkedAt: "2026-01-05T10:00:00Z" }],
  },
  {
    url: "https://github.com/org/repo/issues/1",
    label: "org/repo#1",
    lastLinkedAt: "2026-01-02T10:00:00Z",
    tickets: [
      { id: "3", status: "closed", team: "team-a", linkedAt: "2026-01-01T10:00:00Z" },
      { id: "4", status: "opened", team: "team-b", linkedAt: "2026-01-02T09:00:00Z", escalatedTo: ["platform", "network"] },
      { id: "5", status: "stale", team: "team-a", linkedAt: "2026-01-02T10:00:00Z", escalatedTo: ["platform"] },
    ],
  },
];

const queryClient = new QueryClient();

/** The card as the page renders it, with issues already narrowed by the page's filters. */
function card(shown: LinkedIssue[], anyLinked = true) {
  return (
    <QueryClientProvider client={queryClient}>
      <LinkedIssues issues={shown} anyLinked={anyLinked} />
    </QueryClientProvider>
  );
}

function renderCard(shown: LinkedIssue[] = issues, anyLinked = true) {
  const invalidateQueries = jest.spyOn(queryClient, "invalidateQueries");
  const { rerender } = render(card(shown, anyLinked));
  return { invalidateQueries, rerender };
}

function manyIssues(count: number): LinkedIssue[] {
  return Array.from({ length: count }, (_, i) => ({
    url: `https://example.com/browse/KEY-${i + 1}`,
    label: `KEY-${i + 1}`,
    lastLinkedAt: `2026-01-${String(i + 1).padStart(2, "0")}T10:00:00Z`,
    tickets: [{ id: String(100 + i), status: "closed", team: "team-a", linkedAt: "2026-01-01T10:00:00Z" }],
  }));
}

describe("LinkedIssues", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseTenantTeams.mockReturnValue({
      data: [
        { name: "team-a", label: "Team A" },
        { name: "team-b", label: "Team B" },
      ],
    } as unknown as ReturnType<typeof hooks.useTenantTeams>);
    mockUseEscalationTeams.mockReturnValue({
      data: [
        { name: "platform", label: "Platform" },
        { name: "network", label: "Network" },
      ],
    } as unknown as ReturnType<typeof hooks.useEscalationTeams>);
  });

  it("lists the issue shared by the most tickets first", () => {
    renderCard();

    const rows = screen.getAllByRole("row").slice(1);
    expect(within(rows[0]).getByRole("link", { name: "org/repo#1" })).toHaveAttribute("href", "https://github.com/org/repo/issues/1");
    expect(within(rows[1]).getByRole("link", { name: "KEY-2" })).toBeInTheDocument();
  });

  it("counts the affected teams and names each once", () => {
    renderCard();

    const cells = within(screen.getAllByRole("row")[1]).getAllByRole("cell");
    expect(cells[2]).toHaveTextContent(/^2Team A, Team B$/);
    expect(screen.queryByText("Open Tickets")).not.toBeInTheDocument();
  });

  it("names each team the issue's tickets were escalated to once", () => {
    renderCard();

    const rows = screen.getAllByRole("row");
    expect(within(rows[0]).getByText("Escalated To")).toBeInTheDocument();
    expect(within(rows[1]).getAllByRole("cell")[3]).toHaveTextContent(/^Platform, Network$/);
    expect(within(rows[2]).getAllByRole("cell")[3]).toHaveTextContent(/^-$/);
  });

  it("lists only the issues it is given", () => {
    renderCard([issues[0]]);

    const rows = screen.getAllByRole("row").slice(1);
    expect(rows).toHaveLength(1);
    expect(within(rows[0]).getByRole("link", { name: "KEY-2" })).toBeInTheDocument();
  });

  it("says when nothing matches the filters", () => {
    renderCard([], true);

    expect(screen.getByText("No issues match the filters.")).toBeInTheDocument();
  });

  it("opens the ticket when its chip is clicked", () => {
    renderCard();
    fireEvent.click(screen.getByRole("button", { name: "Open ticket #4" }));

    expect(screen.getByTestId("ticket-modal")).toHaveTextContent("Ticket 4");
  });

  it("is a plain card with its heading, not a collapsible section", () => {
    renderCard();

    expect(screen.getByRole("heading", { name: "Issues and Their Tickets" })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Issues and Their Tickets" })).not.toBeInTheDocument();
    expect(screen.getByRole("table")).toBeInTheDocument();
  });

  it("shows ten issues a page, with Previous and Next", () => {
    renderCard(manyIssues(12));

    expect(screen.getAllByRole("row")).toHaveLength(11); // the header and ten issues
    expect(screen.getByText("Page 1 of 2")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Previous" })).toBeDisabled();

    fireEvent.click(screen.getByRole("button", { name: "Next" }));

    expect(screen.getAllByRole("row")).toHaveLength(3);
    expect(screen.getByText("Page 2 of 2")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Next" })).toBeDisabled();
  });

  it("has no pagination when every issue fits on one page", () => {
    renderCard();

    expect(screen.queryByText(/^Page \d+ of/)).not.toBeInTheDocument();
  });

  it("goes back to the first page when the period or a filter changes the issues", () => {
    const { rerender } = renderCard(manyIssues(12));
    fireEvent.click(screen.getByRole("button", { name: "Next" }));
    expect(screen.getByText("Page 2 of 2")).toBeInTheDocument();

    rerender(card(manyIssues(15)));

    expect(screen.getByText("Page 1 of 2")).toBeInTheDocument();
  });

  it("stays on its page while the issues stay the same", () => {
    const shown = manyIssues(12);
    const { rerender } = renderCard(shown);
    fireEvent.click(screen.getByRole("button", { name: "Next" }));

    rerender(card(shown));

    expect(screen.getByText("Page 2 of 2")).toBeInTheDocument();
  });

  it("refreshes the issues and the ticket after the ticket is saved", () => {
    const { invalidateQueries } = renderCard();
    fireEvent.click(screen.getByRole("button", { name: "Open ticket #4" }));
    fireEvent.click(screen.getByRole("button", { name: "Save ticket" }));

    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ["issue-links"] });
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ["tickets"] });
    expect(invalidateQueries).toHaveBeenCalledWith({ queryKey: ["ticket", "4"] });
  });

  it("explains the empty state", () => {
    renderCard([], false);

    expect(screen.getByText("No tickets were linked to an issue in this period.")).toBeInTheDocument();
  });
});
