"use client";

import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Textarea } from "@/components/ui/textarea";
import { isApiError, reloadDocAnalysisWindows, useDocAnalysisPrompts, useSaveDocAnalysisPrompt } from "@/lib/hooks";
import type { DocAnalysisPrompt } from "@/lib/types/documentation-analysis";
import { cn } from "@/lib/utils";
import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";

/** What the dialog calls each prompt the backend lists. One it lists that is not here still shows, by its key. */
const PROMPT_KINDS: Record<string, { label: string; description: string }> = {
  documentation_classification: {
    label: "Documentation classification",
    description: "Used to judge whether the documentation answers what each closed ticket asked.",
  },
  documentation_routing: {
    label: "Area routing",
    description:
      "Used to choose which areas of the documentation are read for each ticket. {{max_areas}} is replaced with the number of areas allowed per ticket.",
  },
};

function promptKind(key: string): { label: string; description: string } {
  const words = key.replace(/_/g, " ");
  return (
    PROMPT_KINDS[key] ?? {
      label: words.charAt(0).toUpperCase() + words.slice(1),
      description: "Used by the documentation analysis.",
    }
  );
}

type Notice = { tone: "success" | "warning" | "destructive"; text: string; conflict?: boolean };

/** An unsaved edit, with the version that was in use when it was started: a save is sent against that one. */
type Draft = { text: string; baseVersion?: number };

function loadErrorMessage(error: unknown): string {
  if (isApiError(error, 403)) {
    return "You do not have permission to view the documentation analysis prompts.";
  }
  if (isApiError(error) && error.reason === "ANALYSIS_PROMPT_LOAD_FAILED") {
    return "The prompts could not be loaded on the server.";
  }
  return "Failed to load the prompts. Please try again.";
}

function saveErrorNotice(error: unknown): Notice {
  if (isApiError(error, 409)) {
    return {
      tone: "warning",
      text: "Someone else saved this prompt while you were editing, so yours was not saved. Copy any text you want to keep, then load the latest version.",
      conflict: true,
    };
  }
  if (isApiError(error, 403)) {
    return { tone: "destructive", text: "You do not have permission to change this prompt." };
  }
  if (isApiError(error, 400) && error.detail) {
    return { tone: "destructive", text: error.detail };
  }
  if (isApiError(error, 429)) {
    return {
      tone: "warning",
      text: error.detail ?? "This prompt has been saved as often as is allowed in 24 hours. Try again later.",
    };
  }
  if (isApiError(error, 404)) {
    return {
      tone: "destructive",
      text: "The documentation analysis no longer uses this prompt. Reopen the dialog to see the ones it does.",
    };
  }
  return { tone: "destructive", text: "Failed to save the prompt. Please try again." };
}

const NOTICE_TONES = { success: "text-success", warning: "text-warning", destructive: "text-destructive" } as const;

interface PromptDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}

/**
 * The Documentation Analysis page's Prompts dialog: a dropdown picks one of the prompts the analysis
 * sends, and the text box shows the version in use and saves an edit of it as the next version.
 *
 * Results made under a replaced prompt are no longer current, so once the dialog closes after a
 * save the page loads its window again, which starts the run that classifies it under the new text.
 */
export default function DocAnalysisPromptDialog({ open, onOpenChange }: PromptDialogProps) {
  const queryClient = useQueryClient();
  const { data, isFetching, error, refetch } = useDocAnalysisPrompts(open);
  const { mutate: save, isPending: isSaving } = useSaveDocAnalysisPrompt();
  const [selectedKey, setSelectedKey] = useState<string | null>(null);
  const [drafts, setDrafts] = useState<Record<string, Draft>>({});
  const [notice, setNotice] = useState<Notice | null>(null);
  const [savedSinceOpened, setSavedSinceOpened] = useState(false);
  const [confirmingClose, setConfirmingClose] = useState(false);

  const prompts = data?.prompts ?? [];
  const prompt: DocAnalysisPrompt | undefined = prompts.find((candidate) => candidate.key === selectedKey) ?? prompts[0];
  const kind = prompt ? promptKind(prompt.key) : undefined;
  const draft = prompt ? drafts[prompt.key] : undefined;
  const text = draft?.text ?? prompt?.content ?? "";
  const isEdited = (candidate: DocAnalysisPrompt) => {
    const candidateDraft = drafts[candidate.key];
    return candidateDraft !== undefined && candidateDraft.text !== candidate.content;
  };
  const edited = prompt !== undefined && isEdited(prompt);
  const anyEdited = prompts.some(isEdited);
  const showCloseConfirmation = confirmingClose && anyEdited;
  const maxCharacters = data?.maxCharacters ?? Infinity;
  const tooLong = text.length > maxCharacters;
  const showEditor = prompt !== undefined && !isFetching && !error;

  const discard = (key: string) =>
    setDrafts((current) => {
      const { [key]: _discarded, ...rest } = current;
      return rest;
    });

  const close = () => {
    setDrafts({});
    setSelectedKey(null);
    setNotice(null);
    setConfirmingClose(false);
    if (savedSinceOpened) {
      setSavedSinceOpened(false);
      void reloadDocAnalysisWindows(queryClient);
    }
    onOpenChange(false);
  };

  const handleOpenChange = (next: boolean) => {
    if (next) {
      onOpenChange(true);
    } else if (isSaving) {
      // The reply decides whether the page has to load its window again, so wait for it.
    } else if (anyEdited) {
      // Escape or a click outside while this is showing must not count as the answer to it.
      setConfirmingClose(true);
    } else {
      close();
    }
  };

  const handleSave = () => {
    if (!prompt) return;
    setNotice(null);
    save(
      { key: prompt.key, version: draft ? draft.baseVersion : prompt.version, content: text },
      {
        onSuccess: (saved) => {
          discard(saved.key);
          setSavedSinceOpened(true);
          setNotice({
            tone: "success",
            text: `Saved as version ${saved.version}. Tickets are analysed again with it once you close this dialog.`,
          });
        },
        onError: (failure) => setNotice(saveErrorNotice(failure)),
      }
    );
  };

  const loadLatest = () => {
    if (prompt) discard(prompt.key);
    setNotice(null);
    void refetch();
  };

  return (
    <Dialog open={open} onOpenChange={handleOpenChange}>
      <DialogContent data-testid="doc-prompt-dialog" className="max-h-[90vh] overflow-y-auto sm:max-w-3xl">
        <DialogHeader>
          <DialogTitle className="text-xl">Prompts</DialogTitle>
          <DialogDescription>{kind?.description ?? "The prompts the documentation analysis sends."}</DialogDescription>
        </DialogHeader>
        {isFetching && <p className="text-muted-foreground text-sm">Loading prompts...</p>}
        {error && !isFetching && (
          <div className="flex items-center justify-between gap-4">
            <p className="text-destructive text-sm">{loadErrorMessage(error)}</p>
            <Button type="button" variant="outline" onClick={() => void refetch()}>
              Try again
            </Button>
          </div>
        )}
        {showEditor && kind && (
          <>
            <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
              <Select
                value={prompt.key}
                onValueChange={(key) => {
                  setSelectedKey(key);
                  setNotice(null);
                }}
                disabled={isSaving}
              >
                <SelectTrigger className="w-[320px]" aria-label="Prompt" data-testid="doc-prompt-dialog-kind">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  {prompts.map((candidate) => (
                    <SelectItem key={candidate.key} value={candidate.key}>
                      {promptKind(candidate.key).label}
                      {isEdited(candidate) ? " (edited)" : ""}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              <span className="text-muted-foreground text-sm" data-testid="doc-prompt-dialog-version">
                {prompt.version === undefined ? (
                  "No version in use"
                ) : (
                  <>
                    Version <span className="text-foreground font-mono tabular-nums">{prompt.version}</span>
                  </>
                )}
                {edited && " · unsaved changes"}
              </span>
            </div>
            {prompt.version === undefined && (
              <p className="text-warning text-sm">No version of this prompt is in use, so the analysis cannot run. Save one to start it.</p>
            )}
            <Textarea
              value={text}
              onChange={(event) => {
                const value = event.target.value;
                setDrafts((current) => {
                  const started = current[prompt.key];
                  return { ...current, [prompt.key]: { text: value, baseVersion: started ? started.baseVersion : prompt.version } };
                });
                if (!notice?.conflict) setNotice(null);
              }}
              disabled={isSaving}
              spellCheck={false}
              aria-label={`${kind.label} prompt`}
              aria-invalid={tooLong}
              data-testid="doc-prompt-dialog-text"
              className="h-[40vh] min-h-32 resize-none font-mono text-xs md:text-xs"
            />
            <div className="flex items-start justify-between gap-4 text-sm">
              <p className="text-muted-foreground">
                Saving puts the text in use straight away. Results made with the previous text are dropped from the page, and their tickets
                are analysed again.
                {data?.maxSavesPerDay !== undefined && ` Each prompt can be saved ${data.maxSavesPerDay} times in any 24 hours.`}
              </p>
              {Number.isFinite(maxCharacters) && (
                <span
                  className={cn("shrink-0 font-mono tabular-nums", tooLong ? "text-destructive" : "text-muted-foreground")}
                  data-testid="doc-prompt-dialog-length"
                >
                  {text.length.toLocaleString()} / {maxCharacters.toLocaleString()}
                </span>
              )}
            </div>
            {notice && (
              <p className={cn("text-sm", NOTICE_TONES[notice.tone])} role="status" data-testid="doc-prompt-dialog-notice">
                {notice.text}
              </p>
            )}
            {!showCloseConfirmation && (
              <DialogFooter>
                {notice?.conflict ? (
                  <Button type="button" variant="outline" onClick={loadLatest}>
                    Load latest version
                  </Button>
                ) : (
                  edited && (
                    <Button type="button" variant="ghost" onClick={() => discard(prompt.key)} disabled={isSaving}>
                      Discard changes
                    </Button>
                  )
                )}
                <Button
                  type="button"
                  variant="default"
                  onClick={handleSave}
                  disabled={!edited || isSaving || tooLong || text.trim() === "" || notice?.conflict === true}
                >
                  {isSaving ? "Saving..." : "Save"}
                </Button>
              </DialogFooter>
            )}
          </>
        )}
        {showCloseConfirmation && (
          <DialogFooter className="sm:items-center">
            <p className="text-foreground text-sm sm:mr-auto" role="alert">
              You have unsaved changes.
            </p>
            <Button type="button" variant="outline" onClick={() => setConfirmingClose(false)}>
              Keep editing
            </Button>
            <Button type="button" variant="destructive" onClick={close}>
              Discard and close
            </Button>
          </DialogFooter>
        )}
      </DialogContent>
    </Dialog>
  );
}
