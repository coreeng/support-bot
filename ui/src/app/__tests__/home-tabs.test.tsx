import { clearMockUrlParamsInitial, useMockUrlParams as mockUseUrlParams, setMockUrlParamsInitial } from "@/test-utils/mock-url-params";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { useEffect } from "react";
import Home from "../(dashboard)/page";
import { useAuth } from "../../hooks/useAuth";

let mockTicketsMounts = 0;

jest.mock("../../hooks/useAuth", () => ({ useAuth: jest.fn() }));
jest.mock("../../hooks/useHomeTeamFilterReset", () => ({ useHomeTeamFilterReset: jest.fn() }));
jest.mock("../../lib/hooks/useUrlParams", () => ({
  ...jest.requireActual("../../lib/hooks/useUrlParams"),
  useUrlParams: mockUseUrlParams,
}));
jest.mock("../../components/stats/stats", () => ({ __esModule: true, default: () => <div>Stats Page</div> }));
jest.mock("../../components/tickets/tickets", () => ({
  __esModule: true,
  default: function TicketsPage() {
    useEffect(() => {
      mockTicketsMounts++;
    }, []);
    return <div>Tickets Page</div>;
  },
}));
jest.mock("../../components/issues/issues", () => ({ __esModule: true, default: () => <div>Issues Tab</div> }));

/** The tab panel a text is in. */
function panelOf(text: string) {
  return screen.getByText(text).closest('[role="tabpanel"]');
}

describe("Home", () => {
  beforeEach(() => {
    mockTicketsMounts = 0;
    (useAuth as jest.Mock).mockReturnValue({ isLoading: false });
  });

  afterEach(() => clearMockUrlParamsInitial());

  it("shows the stats and opens on the Tickets tab", () => {
    render(<Home />);

    expect(screen.getByText("Stats Page")).toBeInTheDocument();
    expect(screen.getByRole("tab", { name: "Tickets" })).toHaveAttribute("aria-selected", "true");
    expect(panelOf("Tickets Page")).toHaveAttribute("data-state", "active");
    expect(screen.queryByText("Issues Tab")).not.toBeInTheDocument();
  });

  it("opens on the Issues from Tickets tab when the link asks for it, with Tickets hidden", () => {
    setMockUrlParamsInitial({ tab: "issues" });

    render(<Home />);

    expect(screen.getByRole("tab", { name: "Issues from Tickets" })).toHaveAttribute("aria-selected", "true");
    expect(screen.getByText("Issues Tab")).toBeInTheDocument();
    expect(panelOf("Tickets Page")).toHaveAttribute("data-state", "inactive");
    expect(panelOf("Tickets Page")).toHaveClass("data-[state=inactive]:hidden");
  });

  it("switches between tickets and issues, keeping Tickets mounted so its filters keep following the page", async () => {
    const user = userEvent.setup();
    render(<Home />);

    await user.click(screen.getByRole("tab", { name: "Issues from Tickets" }));

    expect(screen.getByText("Issues Tab")).toBeInTheDocument();
    expect(panelOf("Tickets Page")).toHaveAttribute("data-state", "inactive");

    await user.click(screen.getByRole("tab", { name: "Tickets" }));

    expect(panelOf("Tickets Page")).toHaveAttribute("data-state", "active");
    expect(screen.queryByText("Issues Tab")).not.toBeInTheDocument();
    expect(mockTicketsMounts).toBe(1);
  });
});
