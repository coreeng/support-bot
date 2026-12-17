// lib/types.ts

// Re-export dashboard types
export * from "./types/dashboard";
export * from "./types/elevate";

interface RawEscalation {
  id: number | { id: number };
  ticketId: number | { id: number };
  hasThread: boolean;
  openedAt: string;
  resolvedAt: string | null;
  escalatingTeam: string;
  team: {
    name: string;
    types: string[];
  } | null;
  tags?: string[];
  impact?: string | null;
}

export interface RawPaginatedEscalations {
  content: RawEscalation[];
  page: number;
  totalPages: number;
  totalElements: number;
}

export interface Escalation {
  id: string; // stringify the EscalationId
  ticketId: string;
  hasThread: boolean;
  openedAt: string;
  resolvedAt: string | null;
  team: { name: string; label?: string; active?: boolean } | null;
  escalatingTeam: string;
  tags: string[];
  impact: string | null;
}

export interface PaginatedEscalations {
  content: Escalation[];
  page: number;
  totalPages: number;
  totalElements: number;
}

export type TicketLog = {
  date: string;
  event: string;
};

export interface ParsedTicketLog extends TicketLog {
  parsedDate: Date;
}

export type TicketWithLogs = {
  id: string;
  channelId?: string;
  status: string;
  team?: { name: string; label?: string; active?: boolean } | null;
  query?: {
    link?: string;
    text?: string;
    date?: string;
    ts?: string;
  };
  summary?: string | null;
  impact: string;
  tags?: string[];
  escalations?: Escalation[];
  logs?: TicketLog[];
  ratingSubmitted?: boolean;
  assignedTo?: string | null;
  issueLinks?: IssueLink[];
};

/** An issue, in any tracker, that a ticket is linked to. */
export type IssueLink = {
  url: string;
  label: string;
};

/** One issue with every ticket linked to it. */
export interface LinkedIssue extends IssueLink {
  lastLinkedAt: string;
  /** Each linked ticket, with the teams it was escalated to (empty when it wasn't escalated). */
  tickets: { id: string; status: string; team: string | null; linkedAt: string; escalatedTo?: string[] }[];
}

export type TicketTeam = {
  name: string;
  label?: string;
  active?: boolean;
};

export interface EscalationTeam extends TicketTeam {
  types: string[];
}

export type TicketImpact = {
  code: string;
  label: string;
  active?: boolean;
};

export type TicketTag = {
  code: string;
  label: string;
  active?: boolean;
  /** Declared in `enums.tags[].product`; drives the Products View and the summary's product breakdown. */
  product?: boolean;
};

export interface PaginatedTickets {
  content: TicketWithLogs[];
  page: number;
  totalPages: number;
  totalElements: number;
}
export type TimelineFilter = "all" | "year" | "month" | "week" | "today";

export interface AggregatedTicketStats {
  date: string;
  opened: number;
  closed: number;
  escalated: number;
}

export type RatingStats = {
  average: number;
  count: number;
};

export interface SupportMember {
  userId: string; // Slack user ID (used as value in API calls)
  displayName: string; // Email (used for display in UI)
}

export interface AssignmentStatus {
  enabled: boolean;
}

export interface BulkReassignRequest {
  ticketIds: string[]; // Array of ticket IDs
  assignedTo: string; // Slack user ID
}

export interface BulkReassignResult {
  successCount: number;
  successfulTicketIds: string[];
  message: string;
}
