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

- **Documentation varies in size.** Some fits in one prompt. A large repository used to size this
  feature does not: it has about 480 pages, roughly 550–650k tokens, in about 20 product areas. A
  product area is a top-level section of the documentation.
- **Where the documentation comes from is expected to change.** A GitHub repository is the first
  source. A later one may be an MCP server that searches rather than a set of files.

This ADR records the strategy only. Prompts, limits, checks, storage, retry rules, and how and
when a run starts are left to the implementation and can change without amending this ADR.

## Options Considered

Every option ends with one model call that classifies the ticket. The options differ in how the
pages for that call are chosen. Five were considered. "Extra model calls" are the calls made
before the classifying one.

| Option | Extra model calls | Cost per ticket | Main risk |
|---|---|---|---|
| The whole documentation | None | Fixed, highest | Does not fit large documentation |
| Narrowing by product area | One | Fixed | Wrong area; needs documentation arranged in areas |
| Narrowing by keyword search | None | Fixed | Misses a page worded differently from the question |
| An agent with tools | Several, varies | Unpredictable | Cost; must work on every LLM provider |
| Embedding retrieval | None, plus embedding calls | Fixed | Weak on exact names; a second model |

The first three are offered, as the Decision describes. The other two were rejected for now:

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
  narrow if keyword search misses questions that are worded differently from the documentation.

Offering fewer than three was also considered:

- **Only the whole documentation, with no narrowing.** Simplest, but unusable once the
  documentation no longer fits in one prompt.
- **Always narrowing.** One fewer setting, but small documentation would pay for an extra call and
  risk a wrong area for nothing.
- **One way of narrowing only.** Fewer options, but neither has been measured against the other on
  large documentation.

## Decision

Classify each ticket against whole pages of the documentation: all of it when it fits in one
prompt, and the pages the ticket is about when it does not. An installation chooses one of three
ways to supply the pages, with a setting.

- **The whole documentation by default.** One model call is given every page and the thread, and
  classifies the ticket.
- **Narrowing by product area, for documentation too large to send whole.** A first model call
  reads the thread and an index of the documentation's pages, and chooses the product areas the
  question belongs to. The classifying call is then given the pages of those areas only.
- **Narrowing by keyword search, as a second way to narrow.** The bot ranks every page against the
  thread with BM25, a keyword-ranking method, and gives the classifying call the best-ranked pages
  that fit in one prompt. No model call chooses the pages. The ranking is worked out in memory,
  and nothing is stored.
- **Whole pages, not fragments.** However the pages are chosen, the classifying call sees each one
  in full. It is also told which areas or pages it was not given. When the question belongs to one
  of those, it answers that it cannot tell, and not `missing`.
- **Both ways of narrowing are offered so they can be compared.** Which one supplies the right
  pages more often, and at what cost, has not been measured on large documentation. Until it has,
  keyword search is marked experimental.
- **A local copy.** The bot keeps a copy of the documentation repository on the pod and refreshes
  it periodically. Every option above reads from it.
- **Finding documentation is kept apart from classifying.** The part that finds documentation
  answers one question: which documentation is relevant to this thread. The rest of the analysis
  does not know where documentation comes from, so another source can replace the first without
  changing it.

## Consequences

### Positive

- ✅ No new infrastructure: no stored index, no vector database, no queue, no agent loop.
- ✅ Cost per ticket is predictable: one call, or two when narrowing by area, each bounded in size.
- ✅ When the documentation is sent whole or narrowed by area, `missing` means the model read every
  page of the documentation, or of the area, and none answers the question. It does not mean that
  a search found nothing.
- ✅ Sent whole, the documentation cannot be narrowed to the wrong part.
- ✅ Keyword search adds no model call and does not depend on how the documentation is organised.
- ✅ The way documentation is found can be replaced without changing how tickets are classified.

### Negative

- ⚠️ **Sending the documentation whole has a ceiling.** Documentation that no longer fits in one
  prompt has to be narrowed instead.
- ⚠️ **Narrowing can leave out the page that answers the question.** The first call may choose the
  wrong area, or the keyword search may rank the page too low. A `missing` verdict can then be
  wrong. How often this happens has to be measured on real tickets.
- ⚠️ **Keyword search matches words, not meaning.** A question worded differently from the
  documentation can rank the right page low.
- ⚠️ **Narrowing by area depends on how the documentation is organised.** Areas are top-level
  sections, so a repository with no such sections, or with one very large section, does not fit.
- ⚠️ **Three ways to supply documentation** have to be maintained, documented and chosen between.
- ⚠️ **Cost.** Every ticket sends the documentation or a large part of it, far more than the
  existing classification, which sends only the thread.
- ⚠️ **Documentation content is sent to the LLM provider**, which the bot has not done before.
- ⚠️ **The split between finding and classifying was designed with one source built.** A second
  source may need it adjusted.
