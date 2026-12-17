import { act, render } from "@testing-library/react";
import TeamSelector from "../../components/TeamSelector";
import { TeamFilterProvider } from "../../contexts/TeamFilterContext";
import { mockUrl, setMockUrl } from "../../test-utils/mock-navigation";
import { useHomeTeamFilterReset } from "../useHomeTeamFilterReset";

// The real URL handling, team context and sidebar selector, so the hook sees the sidebar load as it does in the app:
// first the user's first team, then the team the link names.
jest.mock("next/navigation", () => jest.requireActual("../../test-utils/mock-navigation").mockNavigation);
jest.mock("next-auth/react", () => ({
  useSession: () => ({
    status: "authenticated",
    data: {
      user: {
        email: "user@example.com",
        roles: [],
        teams: [
          { name: "team-a", label: "Team A", types: ["tenant"] },
          { name: "team-b", label: "Team B", types: ["tenant"] },
        ],
      },
    },
  }),
  signOut: jest.fn(),
}));

function Home() {
  useHomeTeamFilterReset();
  return null;
}

function renderHome() {
  render(
    <TeamFilterProvider>
      <TeamSelector />
      <Home />
    </TeamFilterProvider>
  );
}

const FILTERS = "teamFilter=team-c&page=2&issueTeam=team-c&issueEscalatedTo=platform";

describe("useHomeTeamFilterReset", () => {
  beforeEach(() => setMockUrl(""));

  it("keeps a shared link's filters when it names a sidebar team other than the user's first", () => {
    setMockUrl(`team=team-b&${FILTERS}`);

    renderHome();

    expect(mockUrl().toString()).toBe(`team=team-b&${FILTERS}`);
  });

  it("keeps a shared link's filters when it names the user's first team", () => {
    setMockUrl(`team=team-a&${FILTERS}`);

    renderHome();

    expect(mockUrl().toString()).toBe(`team=team-a&${FILTERS}`);
  });

  it("clears both tabs' team filters, and nothing else, when the user then changes the sidebar's team", () => {
    setMockUrl(`team=team-b&tab=issues&issueSearch=KEY&${FILTERS}`);
    renderHome();

    act(() => setMockUrl(`team=team-a&tab=issues&issueSearch=KEY&${FILTERS}`));

    expect(Object.fromEntries(mockUrl())).toEqual({ team: "team-a", tab: "issues", issueSearch: "KEY", page: "0" });
  });
});
