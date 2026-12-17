"use client";

import IssuesTab from "@/components/issues/issues";
import LoadingSkeleton from "@/components/LoadingSkeleton";
import StatsPage from "@/components/stats/stats";
import TicketsPage from "@/components/tickets/tickets";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { useAuth } from "@/hooks/useAuth";
import { useHomeTeamFilterReset } from "@/hooks/useHomeTeamFilterReset";
import { enumValidator, useUrlParams } from "@/lib/hooks/useUrlParams";
import { Link2, Ticket } from "lucide-react";

const HOME_TABS = ["tickets", "issues"] as const;

export default function Home() {
  const { isLoading } = useAuth();
  // The open tab lives in the URL, so a link can open Home on the issues.
  const [params, setParams] = useUrlParams({ tab: "tickets" }, { tab: enumValidator(HOME_TABS, "tickets") });
  useHomeTeamFilterReset();

  if (isLoading) {
    return <LoadingSkeleton />;
  }

  return (
    <div className="space-y-6">
      <StatsPage />
      <Tabs value={params.tab} onValueChange={(tab) => setParams({ tab })} className="space-y-4">
        <TabsList>
          <TabsTrigger value="tickets" className="cursor-pointer">
            <Ticket className="h-4 w-4" />
            Tickets
          </TabsTrigger>
          <TabsTrigger value="issues" className="cursor-pointer">
            <Link2 className="h-4 w-4" />
            Issues from Tickets
          </TabsTrigger>
        </TabsList>
        {/* Tickets stays mounted while hidden, as it was before Home had tabs, so its page and filters keep following
            the date and the sidebar while Issues from Tickets is open. */}
        <TabsContent value="tickets" forceMount className="space-y-6 data-[state=inactive]:hidden">
          <TicketsPage />
        </TabsContent>
        <TabsContent value="issues" className="space-y-6">
          <IssuesTab />
        </TabsContent>
      </Tabs>
    </div>
  );
}
