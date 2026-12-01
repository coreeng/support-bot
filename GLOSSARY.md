# support-bot

## Documentation analysis

**Source**:
Where the documentation comes from.
_Avoid_: data source

**Page**:
One document held by a **Source**. It is always sent to the model whole.
_Avoid_: file, fragment

**Area**:
A named group of **Pages**. The **Source** decides how its pages are grouped.
_Avoid_: product area, section

**Thread**:
The Slack conversation of a closed ticket, which the analysis compares with the documentation.

**Context mode**:
How **Pages** are chosen for a **Thread**: all of them (`whole`), those of the **Areas** a
model call picks (`routed`), or those a keyword search ranks highest (`bm25`).
_Avoid_: retrieval mode, context, strategy

**Version**:
What identifies the documentation a result was made against.
