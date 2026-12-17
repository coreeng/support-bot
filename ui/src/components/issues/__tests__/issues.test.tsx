import { clearMockUrlParamsInitial, useMockUrlParams as mockUseUrlParams, setMockUrlParamsInitial } from "@/test-utils/mock-url-params";
import { render, screen } from "@testing-library/react";
import IssuesTab, { withinAYear } from "../issues";

jest.mock("../../../lib/hooks/useUrlParams", () => ({
  ...jest.requireActual("../../../lib/hooks/useUrlParams"),
  useUrlParams: mockUseUrlParams,
}));
jest.mock("../IssuesFromTickets", () => ({
  __esModule: true,
  default: ({ dateRange }: { dateRange?: { from?: string; to?: string } }) => (
    <div data-testid="issues-from-tickets">
      {dateRange?.from} to {dateRange?.to}
    </div>
  ),
}));

const DAY_MS = 24 * 60 * 60 * 1000;
const NOTE = "Issues go back at most a year, so this shows the last year of the period.";

/** The days the shown period spans, not counting its first. */
function shownSpanInDays() {
  const [from, to] = (screen.getByTestId("issues-from-tickets").textContent ?? "").split(" to ");
  return (Date.parse(to) - Date.parse(from)) / DAY_MS;
}

describe("IssuesTab", () => {
  afterEach(() => clearMockUrlParamsInitial());

  it("shows Home's default period, the last week", () => {
    render(<IssuesTab />);

    expect(shownSpanInDays()).toBe(7);
    expect(screen.queryByText(NOTE)).not.toBeInTheDocument();
  });

  it("shows Home's custom range", () => {
    setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2026-01-01", dateTo: "2026-01-31" });

    render(<IssuesTab />);

    expect(screen.getByTestId("issues-from-tickets")).toHaveTextContent("2026-01-01 to 2026-01-31");
  });

  it("keeps a custom range of exactly a year whole", () => {
    setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2025-01-31", dateTo: "2026-01-31" });

    render(<IssuesTab />);

    expect(screen.getByTestId("issues-from-tickets")).toHaveTextContent("2025-01-31 to 2026-01-31");
    expect(screen.queryByText(NOTE)).not.toBeInTheDocument();
  });

  it("shows only the last year of a longer custom range, and says so", () => {
    setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2024-01-01", dateTo: "2026-01-31" });

    render(<IssuesTab />);

    expect(screen.getByTestId("issues-from-tickets")).toHaveTextContent("2025-01-31 to 2026-01-31");
    expect(screen.getByText(NOTE)).toBeInTheDocument();
  });

  it("shows the last year for All Time, and says so", () => {
    setMockUrlParamsInitial({ dateFilter: "all", dateFrom: "", dateTo: "" });

    render(<IssuesTab />);

    expect(shownSpanInDays()).toBe(365);
    expect(screen.getByText(NOTE)).toBeInTheDocument();
  });

  it("falls back to the last week when a custom range is in the wrong order", () => {
    setMockUrlParamsInitial({ dateFilter: "custom", dateFrom: "2026-02-01", dateTo: "2026-01-01" });

    render(<IssuesTab />);

    expect(shownSpanInDays()).toBe(7);
  });
});

describe("withinAYear", () => {
  it("leaves an open-ended range alone", () => {
    expect(withinAYear({ from: "2026-01-01" })).toEqual({ range: { from: "2026-01-01" }, shortened: false });
  });
});
