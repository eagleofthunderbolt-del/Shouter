# Proposed Decision: Symmetric Two-Agent Engineering Model

**Status:** PROPOSED — NOT APPROVED  
**Authority:** Project Owner  
**Date:** 2026-12-14  
**Supersedes:** No approved decision. This corrects the direction of the initial research recommendation.

## Proposal

HEI has exactly two operational AI agents. Both agents are full engineering agents and both are capable of investigating, designing, coding, testing, implementing, and reviewing.

Neither agent has a permanent Implementer identity or a permanent Reviewer identity.

For a given work item:
- Agent A develops its own solution and independently reviews Agent B's solution.
- Agent B develops its own solution and independently reviews Agent A's solution.

The coding and reviewing responsibilities are reciprocal and attached to the work item, not permanently attached to an agent.

## Important unresolved design question

The phrase "both code for self, reviewer for the other" does not yet establish whether both agents should:
1. Independently implement the same task and cross-review both implementations;
2. Divide a task into separate components, with each agent implementing its component and reviewing the other's component; or
3. Use a hybrid approach selected by task complexity and risk.

These are materially different workflows. This proposal does not silently choose one.

## Required safeguards

- Both agents receive the same approved requirements and acceptance criteria.
- Each agent must inspect the other's actual artifacts and evidence, not merely its summary.
- A review must identify concrete defects, violated criteria, missing tests, and reproducible risks.
- Neither agent may approve its own work.
- A disagreement must be resolved using requirements, tests, source evidence, or Project Owner escalation, not endless debate.
- The workflow must have bounded review and correction cycles.
- Every agent must produce tangible engineering outputs. Discussion alone is not progress.
- Both agents' outputs, reviews, test results, and decisions must be recorded with work-item IDs and commit references.

## Research disposition

The research document's permanently specialized Implementer/Reviewer recommendation is not accepted as the target model. Its findings about evidence-based review, external verification, bounded loops, context retrieval, and persistent memory remain research inputs, not automatically approved policy.

## Approval

No operating framework or agent prompt is changed by this proposal. Project Owner approval is required before adoption.
