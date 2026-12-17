import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, render, screen } from "@testing-library/react";
import Home from "../(dashboard)/page";
import { useAuth } from "../../hooks/useAuth";
import * as hooks from "../../lib/hooks";
import { mockUrl, setMockUrl } from "../../test-utils/mock-navigation";

// The real Home, Tickets tab and URL handling, so the tabs' resets run as they do in the app, writes and all.
jest.mock("next/navigation", () => jest.requireActual("../../test-utils/mock-navigation").mockNavigation);
jest.mock("../../lib/hooks");
jest.mock("../../hooks/useAuth", () => ({ useAuth: jest.fn() }));
jest.mock("../../contexts/TeamFilterContext", () => ({ useTeamFilter: jest.fn() }));
jest.mock("../../components/stats/stats", () => ({ __esModule: true, default: () => <div>Stats Page</div> }));
jest.mock("../../components/issues/issues", () => ({ __esModule: true, default: () => <div>Issues Tab</div> }));
jest.mock("../../components/tickets/EditTicketModal", () => ({ __esModule: true, default: () => null }));

const mockUseTeamFilter = jest.requireMock("../../contexts/TeamFilterContext").useTeamFilter as jest.Mock;

/** The sidebar's "View as" scope: a team, or every team. */
function viewAs(team: string | null) {
  mockUseTeamFilter.mockReturnValue({
    selectedTeam: team,
    effectiveTeams: team ? [team] : [],
    hasNoTeamScope: false,
    isViewingAllTeams: !team,
    isViewingAsEscalationTeam: false,
    setSelectedTeam: jest.fn(),
  });
}

function renderHome() {
  const client = new QueryClient();
  const home = () => (
    <QueryClientProvider client={client}>
      <Home />
    </QueryClientProvider>
  );
  const { rerender } = render(home());
  return { rerender: () => rerender(home()) };
}

describe("Home's filters", () => {
  beforeEach(() => {
    jest.clearAllMocks();
    setMockUrl("");
    (useAuth as jest.Mock).mockReturnValue({ isLoading: false });
    // Five pages of tickets, so the Tickets tab can be on a later page.
    const tickets = { data: { content: [], page: 0, totalPages: 5, totalElements: 75 }, isLoading: false, error: null };
    (hooks.useTickets as jest.Mock).mockReturnValue(tickets);
    (hooks.useAllTickets as jest.Mock).mockReturnValue(tickets);
    (hooks.useRegistry as jest.Mock).mockReturnValue({ data: { impacts: [], tags: [] } });
    (hooks.useTenantTeams as jest.Mock).mockReturnValue({ data: [] });
    (hooks.useAssignmentEnabled as jest.Mock).mockReturnValue({ data: false });
  });

  it("sends Tickets back to its first page when the date changes while Issues from Tickets is open", () => {
    viewAs(null);
    setMockUrl("tab=issues&page=2");
    renderHome();
    expect(screen.getByText("Issues Tab")).toBeInTheDocument();

    // The date filter above the tabs.
    act(() => setMockUrl("tab=issues&page=2&dateFilter=lastMonth"));

    expect(mockUrl().get("page")).toBe("0");
  });

  it("clears both tabs' team filters when the sidebar's team changes while Issues from Tickets is open", () => {
    viewAs("team-a");
    setMockUrl("tab=issues&teamFilter=team-c&page=2&issueTeam=team-c&issueEscalatedTo=platform");
    const { rerender } = renderHome();

    viewAs("team-b");
    rerender();

    expect(Object.fromEntries(mockUrl())).toEqual({ tab: "issues", page: "0" });
  });

  it("clears the Issues from Tickets filters when the sidebar's team changes while Tickets is open", () => {
    viewAs("team-a");
    setMockUrl("issueTeam=team-c&issueEscalatedTo=platform&issueSearch=KEY");
    const { rerender } = renderHome();
    expect(screen.queryByText("Issues Tab")).not.toBeInTheDocument();

    viewAs("team-b");
    rerender();

    expect(Object.fromEntries(mockUrl())).toEqual({ issueSearch: "KEY", page: "0" });
  });
});
