# HEI Decisions

This file is the shared, authoritative decision ledger for the HEI repository. Each record distinguishes an Owner-confirmed decision from a proposal. Historical records are not silently deleted; superseding decisions must identify what they supersede.

## HEI-D-0001 — HEI and Shouter are separate projects
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** HEI is the engineering intelligence framework. Shouter is a separate project being created from zero. No former Hooker architecture, assumptions, implementation details, or design are to be inherited by Shouter. HEI must not depend on Hooker as a transport component.

## HEI-D-0002 — Task-specific Implementer and Reviewer roles
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** Use a hybrid collaboration model. Both AI applications may jointly investigate, discuss, propose, and challenge. For each implementation task, one AI is designated Implementer and the other Reviewer. Roles are assigned per task and are not permanent identities. The Implementer owns production changes for that task; the Reviewer independently assesses the submitted artifact.

## HEI-D-0003 — Two-stage review direction
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** Review uses a staged information-release design. Stage 1 protects independent judgment by withholding the Implementer's private reasoning and implementation history. Stage 2 supplies authoritative requirements, acceptance criteria, constraints, relevant decisions, and implementation context so the Reviewer can reassess requirements conformance. If identity cannot be concealed, the review must disclose that limitation and must not be labelled fully blind.

## HEI-D-0004 — Mandatory memory preflight
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** Relevant persistent memory and prior decisions must be checked before responding or acting on HEI engineering work. The check must produce verifiable evidence, not merely an assertion that memory was checked. Missing or conflicting authoritative context must be reported and must block dependent actions.

## HEI-D-0005 — Independent diagnostics authority
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** ChatGPT is the independent diagnostic investigator for HEI. Implementer and Reviewer may provide ordinary records and evidence but may not initiate, schedule, suppress, configure, or control diagnostic investigations. Do not claim continuous/background monitoring unless a separate scheduler and access path are actually implemented and tested.

## HEI-D-0006 — Immutable artifact and evidence-based verdict
**Status:** CONFIRMED BY OWNER  
**Date:** 2026-12-15  
**Decision:** Handoffs identify the exact artifact using a full immutable commit SHA. Reviewer verdicts are tied to that exact artifact and supported by reproducible evidence. A PASS does not authorize merge or release and does not establish correctness outside the tested and reviewed scope.

## HEI-D-0007 — MVP before architecture expansion
**Status:** CONFIRMED IMPLEMENTATION DIRECTION  
**Date:** 2026-12-15  
**Decision:** The first implementation milestone is a small, testable engineering loop: memory gate, role declaration, reliable artifact handoff, independent review, independent test execution, and structured PASS/FAIL/BLOCKED verdict. Advanced HEI capabilities remain future scope until one complete cycle is demonstrated.

## HEI-D-0008 — Protocol is not implementation
**Status:** CONFIRMED GOVERNANCE PRINCIPLE  
**Date:** 2026-12-15  
**Decision:** A documented protocol is not an implemented control. A planned capability is not a verified capability. Implementation claims require an implementation location, an executable acceptance test, a recorded result, and reproducible evidence.

## Owner wording preserved
> "Remove the hooker part I'm gonna create shouter from zero."

> "Yes diagnostics will be done by you"

> "Complete the hei mvp"
