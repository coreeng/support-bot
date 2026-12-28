# ADR: Documentation Gap Analysis

**Status:** Accepted

## Context

Support engineers answer the same questions repeatedly because the platform's tenant-facing
documentation does not cover them, or covers them wrongly. The bot already classifies why each
closed ticket was raised ([ADR-002](adr-002-automated-analysis-workflow.md)), but nothing compares
a ticket with the documentation, so nobody can say which pages are missing or wrong.

This feature compares each closed ticket's Slack thread with the documentation and gives the
ticket one of four classifications:

- `correct`: the documentation answers the question, and agrees with the answer support gave.
- `incorrect`: the documentation addresses the question and conflicts with the answer support
  gave. A person decides which of the two is right.
- `missing`: it is a documentation question, and no page answers it.
- `not_applicable`: it is not a question documentation could answer.

To make the comparison, a model has to be shown the documentation that matters for a ticket. How
it gets that documentation is the main decision, and two things shape it:

- **Documentation varies in size.** Some fits in one prompt. A large repository does not, so
  other ways of supplying it have to be considered.
- **Where the documentation comes from is expected to change.** A GitHub repository is the first
  source. A later one may be an MCP server that searches rather than a set of files.

This ADR records the strategy only. Prompts, limits, checks, storage, retry rules, and how and
when a run starts are left to the implementation and can change without amending this ADR.

## Options Considered

In every option one model call classifies the ticket against the pages chosen for it, and the
options differ in how those pages are chosen. Narrowing by area can also settle a ticket before that
call, as the Decision describes. Five were considered. "Extra model calls" are the calls made
before the classifying one.

| Option | Extra model calls | Cost per ticket | Main risk |
|---|---|---|---|
| The whole documentation | None | Fixed, highest | Does not fit large documentation |
| Narrowing by area | One | Fixed | Wrong area; needs documentation arranged in areas |
| Narrowing by keyword search | None | Fixed | Misses a page worded differently from the question |
| An agent with tools | Several, varies | Unpredictable | Cost; must work on every LLM provider |
| Embedding retrieval | None, plus embedding calls | Fixed | Weak on exact names; a second model |

The first two are built. Each installation of the bot chooses one of them with a setting, as the
Decision describes. The other three were rejected:

- **Narrowing by keyword search.** The bot ranks every page against the thread with BM25, a
  keyword-ranking method, and gives the classifying call the best-ranked pages that fit in one
  prompt. No model call chooses the pages. Rejected after a trial: it was built and compared with
  narrowing by area on real support threads, and it supplied the right pages less often.
- **An agent with tools.** The model asks the bot to search and read the documentation, over
  several calls, until it has seen enough. It works at any size and reads only what it needs.
  Rejected for now: the bot has no such loop, the cost per ticket is unpredictable, it would have
  to work on every LLM provider the bot supports, and what a model may run on the pod has to be
  contained. It could be built later as another source.
- **Embedding retrieval.** A second model turns the pages and the thread into vectors, and the
  pages closest to the thread are sent. It matches meaning, where keyword search matches words.
  Rejected for now: the second model has to be configured for every LLM provider, the vectors
  have to be worked out again whenever the documentation changes, and it is weaker than keyword
  search on exact names such as error codes and settings. It could be added as another way to
  narrow for documentation that is not arranged in areas.

## Decision

Classify each ticket against whole pages of the documentation. An installation chooses one of two
ways to supply the pages with a setting, and every ticket of that installation is classified that
way: the bot never switches from one to the other by itself. Each way is a context mode, named
`whole` and `routed` in the setting. A context mode works on the pages of any source that holds
pages, so it is not tied to GitHub.

- **The whole documentation (`whole`), the default.** One model call is given every page and the
  thread, and classifies the ticket. A ticket whose pages and thread do not fit in one prompt fails;
  it is not narrowed instead. When the documentation outgrows one prompt, the operator switches the
  installation to narrowing by area.
- **Narrowing by area, for documentation too large to send whole.** A first model call, the
  routing call, reads the thread and an index of the documentation's pages, states the question and
  its tags, and chooses up to a configured number of areas the question belongs to. The classifying
  call is then given the pages of those areas, with the pages that belong to no area, which are
  sent with every ticket. When the chosen areas do not fit in one prompt together, only the first
  is sent. The routing call can also settle a ticket without a classifying call: when it finds that
  the thread is not a documentation question, the ticket is recorded as `not_applicable`. When it
  finds that no area covers the question, the classifying call is given the pages that belong to
  no area alone; documentation with no such pages has nothing left to read, and the ticket is
  recorded as `missing`.
- **Whole pages, not fragments.** However the pages are chosen, the classifying call sees each one
  in full. It is also told which areas it was not given. When the question belongs to one of
  those, it answers that it cannot tell, and not `missing`. That answer is not a classification:
  the ticket is recorded as a failed attempt with the reason `undetermined`, like an answer that
  cannot be read, and is tried again up to the configured number of attempts.
- **A local copy.** The bot keeps a copy of the documentation repository on the pod and refreshes
  it periodically. Every option above reads from it.
- **Finding documentation is kept apart from classifying.** The part that finds documentation
  answers which documentation is relevant to this thread. It may also state the question and its
  tags, and settle a ticket as `not_applicable` or `missing` without the classifying call, as
  narrowing by area does; the rest of the analysis records what it says. The rest does not know
  where documentation comes from, so another source can replace the first without changing it.
- **A gap is a page that needs one kind of work.** The tickets a person should handle together
  are grouped by a place in the documentation, not by a topic a model names. A conflicting ticket
  belongs to the page it cites. For a missing one the classifying call, which has the pages in
  front of it, also says which page the answer should be added to, or that none is the place for
  it; those are grouped by area as needing a new page, together with the missing tickets no call
  placed: those settled without the classifying call, and those whose call named a page that does
  not exist. A page's conflicts and its missing answers are two gaps, not one: a conflict needs
  someone to decide which of the page and support is right, a missing answer needs writing. A
  missing ticket counts under the area of the page its answer belongs on, so that the counts by
  area and the gaps agree. Nothing is stored for a gap and no call makes one, so the same tickets
  always give the same gaps. Having a model sort tickets into gaps of its own naming
  was considered and left out: the gaps then depend on the order the tickets were seen in, two
  near-identical gaps can form, and regrouping to fix that changes gaps people have already seen.
  The cost is a coarser grouping: one page can gather unrelated questions, and the tickets that
  need a new page are told apart only by area and by the heading suggested for each.
- **The thread is sanitised first.** The thread is passed through the sanitisation an installation
  configures under [ADR-005](adr-005-configurable-thread-sanitisation.md) before a source or a
  model is given it, as for the existing analysis. Whatever those rules do not remove reaches the
  LLM provider.

## Consequences

### Positive

- ✅ No new infrastructure: no stored index, no vector database, no queue, no agent loop.
- ✅ Cost per ticket is predictable: one call with the whole documentation, one or two when narrowing
  by area, each bounded in size.
- ✅ When a classifying call is made, `missing` means the model read every page it was given, the
  whole documentation or the areas it was given with the pages that belong to no area, and none
  answers the question. It does not mean that a search found nothing.
- ✅ Sent whole, the documentation cannot be narrowed to the wrong part.
- ✅ The way documentation is found can be replaced without changing how tickets are classified.

### Negative

- ⚠️ **Sending the documentation whole has a ceiling.** Documentation that no longer fits in one
  prompt has to be narrowed instead, and its tickets fail until the operator changes the setting.
- ⚠️ **Narrowing can leave out the page that answers the question.** The first call may choose the
  wrong area. The classifying call is told which areas it was not given, and answers that it
  cannot tell (`undetermined`) when the question may belong to one of them, but it can still answer
  `missing`, which can then be wrong. How often this happens has to be measured on real tickets.
  The page counts the tickets whose last attempt was `undetermined`; a ticket that succeeds on a
  later attempt is no longer counted, so a rate over time needs the logs or metrics.
- ⚠️ **Narrowing by area can answer `missing` without reading an area's pages.** When the first
  call finds no area that covers the question, that is decided from the index alone: each page's
  path, title and description, not its text. Only the pages that belong to no area are then read,
  and the ticket is recorded as `missing` when they do not answer it, or without any page being
  read when there are none. A page that answers the question under a poor title can be missed this
  way. These results are stored like any other `missing`: under narrowing by area they are the
  current results with no area, which the page lists apart and the runbook shows how to find.
- ⚠️ **Narrowing by area depends on how the documentation is organised.** A repository that is not
  arranged in areas, or that has one very large area, does not fit.
- ⚠️ **Two ways to supply documentation** have to be maintained, documented and chosen between.
- ⚠️ **Cost.** Every ticket sends the documentation or a large part of it, far more than the
  existing classification, which sends only the thread.
- ⚠️ **Documentation content is sent to the LLM provider**, which the bot has not done before.
- ⚠️ **The split between finding and classifying was designed with one source built.** A second
  source may need it adjusted.
