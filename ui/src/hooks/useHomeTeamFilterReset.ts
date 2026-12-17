"use client";

import { useTeamFilter } from "@/contexts/TeamFilterContext";
import { useUrlParams } from "@/lib/hooks/useUrlParams";
import { useEffect, useRef } from "react";

/**
 * Clears Home's team filters, the Tickets tab's and the Issues from Tickets tab's, when the user changes the sidebar's
 * "View as" team, so both tabs follow the new team whichever one is open. Home calls it because Home stays mounted
 * while the tabs change.
 *
 * Everything is cleared in one write. The Tickets tab clears its own team filter in the same render (tickets.tsx), and
 * two URL writes in one render both start from the same URL, so the later one would undo the earlier. Home's effect
 * runs after its children's, so this write is the one that lands, and it includes the Tickets tab's keys.
 *
 * While the page loads, the sidebar starts on the user's first team and then moves to the link's `team`, if it names
 * one; those moves aren't the user's, so a shared link keeps its filters.
 */
export function useHomeTeamFilterReset() {
  const { selectedTeam } = useTeamFilter();
  const [url, setParams] = useUrlParams({ team: "", teamFilter: "", page: "0", issueTeam: "", issueEscalatedTo: "" });
  const prevSelectedTeamRef = useRef<string | null>(null);
  const loadedRef = useRef(false);

  useEffect(() => {
    const prev = prevSelectedTeamRef.current;
    prevSelectedTeamRef.current = selectedTeam;
    if (!loadedRef.current) {
      loadedRef.current = selectedTeam !== null && (!url.team || url.team === selectedTeam);
      return;
    }
    if (prev !== selectedTeam) setParams({ teamFilter: "", page: "0", issueTeam: "", issueEscalatedTo: "" });
  }, [selectedTeam, url.team, setParams]);
}
