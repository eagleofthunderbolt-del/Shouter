# HEI Framework Research

**Record type:** Research synthesis and architecture recommendations  
**Date:** 2026-12-14  
**Status:** Initial research complete; recommendations are proposals, not adopted governance  
**Scope:** Prompt engineering, context engineering, agent-loop engineering, software-engineering agents, independent review, verification, evaluation, and alternatives to prompt-only improvement.

## 1. Executive conclusion

HEI should be designed as a **bounded, evidence-driven engineering execution system**, not as two conversational prompts expected to coordinate themselves.

The most important performance lever is the complete operating harness around the models: task intake, authoritative context, tool access, state transitions, execution feedback, independent review, verification, persistent records, and evaluation. Prompt quality matters, but prompts cannot substitute for missing execution controls or objective tests.

Operating principle:

> Every active work cycle must produce an observable state change, an artifact, an executed action, a verification result, or a specific blocker. Discussion alone does not count as progress.

HEI retains exactly two operational AI agents:
- **Implementer:** investigation, implementation, tests, and evidence preparation.
- **Reviewer:** independent scrutiny, evidence inspection, reproduction of relevant checks, and a clear verdict.

A deterministic workflow/state machine may coordinate the agents. It is not a third AI agent. Independent diagnostics remain outside the two-agent operational pair and under Project Owner authority.

GitHub is the durable source of truth. Chat history is not the canonical record. Routine copying, relaying, and repeated status requests should be minimized wherever connected tools and permissions allow.

This research does not recommend measuring HEI by comparison with one AI working alone. HEI should be assessed against its own acceptance criteria, reliability, defect outcomes, time, iteration counts, and operational cost.

## 2. Research method and evidence quality

Research was conducted across scholarly-paper discovery and metadata, academic search, and technical/web research. The synthesis covers foundational, widely cited work and newer 2025–2026 studies. The literature is uneven:
- Foundational papers such as ReAct, Reflexion, Lost in the Middle, SWE-bench, and SWE-agent have established research visibility.
- Some 2025–2026 papers are preprints, repository records, small case studies, or newly indexed work. Their findings are useful signals, not universal laws.
- A benchmark score should not be transferred directly to HEI. Models, task distributions, repositories, tools, and evaluation protocols differ.
- The independent code-review study cited below is a small single-organization case study. It supports the possibility of complementary reviewer coverage, not a universal guarantee.
- The literature does not establish one universally best prompt format or reasoning template.

## 3. Prompt engineering

### 3.1 Prompts are operational contracts

An agent prompt should define:
1. Mission and responsibility.
2. Scope and explicit non-responsibilities.
3. Required inputs and authoritative sources.
4. Allowed tools and permission boundaries.
5. Required actions and deliverables.
6. Acceptance criteria and verification obligations.
7. State-transition rules.
8. Failure, uncertainty, and escalation behavior.
9. Output schema and evidence requirements.
10. Stop conditions and prohibited behaviors.

This is more reliable than relying on role-play language such as “be an expert,” “think deeply,” or “be rigorous.” Role labels may orient the model, but measurable obligations must define success.

### 3.2 Modular, layered instructions

Recommended prompt architecture:
- **Stable system contract:** identity, authority, safety, role boundary, immutable rules.
- **Task packet:** task-specific goal, constraints, acceptance criteria, scope.
- **Context packet:** retrieved repository facts, current state, relevant decisions, evidence.
- **Tool contract:** available actions, permissions, expected tool results.
- **Output contract:** fixed-format status and evidence.
- **Runtime state:** current workflow state, remaining budget, previous attempts, unresolved blockers.

Avoid copying the entire governance manual into every task. Retrieve applicable rules and keep the active task packet concise.

### 3.3 Examples and reasoning scaffolds

Few-shot examples can teach the expected shape of recurring deliverables, especially review findings, test evidence, defect classification, and handoff records. Include examples because they represent recurring cases, not merely to make prompts longer.

Reasoning scaffolds should guide work into observable stages: inspect, identify evidence, form a testable hypothesis, act, observe, verify, and record. Do not require long internal monologues or reward verbose explanations. Request concise decision summaries and evidence, not private chain-of-thought.

### 3.4 Prompt formatting and sensitivity

Research finds that meaning-preserving changes in prompt format can materially affect performance. Sclar et al. report substantial prompt-format sensitivity in few-shot settings; He et al. report format-dependent differences across tasks and models. Therefore:
- Use one consistent, readable format for operational prompts.
- Do not assume Markdown, JSON, YAML, or prose is universally superior.
- Use structured output where downstream processing needs it.
- Validate major prompt rewrites on a fixed evaluation set.
- Record prompt version, model, task set, and results so regressions are detectable.

JSON or another strict schema is useful for control-plane outputs such as verdicts and state transitions. It is not a reason to force all technical reasoning into rigid JSON.

### 3.5 Prompt anti-patterns

Avoid contradictory or duplicated rules; unlimited “think harder” or “review again” instructions; vague demands such as “make it perfect”; role descriptions without concrete actions; excessively long prompts containing irrelevant history; asking an agent to certify its own work; requiring permission for ordinary reversible steps already authorized; and treating a polished report as evidence that work occurred.

## 4. Context engineering and durable memory

### 4.1 Separate durable memory from active working context

The GitHub HEI repository is the durable source of truth. Chat history is not canonical. The active context for a task should be a curated packet assembled from repository records and current evidence.

Recommended durable record categories:
- Charter and authority.
- Decision register with status and rationale.
- Current operating procedure.
- Agent role contracts and prompt versions.
- Work-item records and acceptance criteria.
- Research and source register.
- Change register.
- Failure lessons and corrective actions.
- Diagnostic records and metric definitions.

Distinguish **approved policy**, **proposed design**, **verified fact**, **hypothesis**, and **historical record**. A proposal must not silently become policy.

### 4.2 Task-specific retrieval

For each task, retrieve only:
- Current task and acceptance criteria.
- Relevant current architecture and files.
- Applicable approved decisions.
- Relevant failure lessons.
- Related previous work and unresolved issues.
- Required test and verification instructions.

Prefer exact paths, commit hashes, issue identifiers, and source references. If the task depends on a repository file, retrieve the file rather than trusting a summary.

### 4.3 Long-context risks

Liu et al., in *Lost in the Middle*, show that models can perform worse when relevant information is buried in long inputs. A large context window therefore does not guarantee reliable retrieval or use.

Implications:
- Put the active task, critical constraints, and acceptance criteria prominently.
- Keep authoritative current state separate from historical discussion.
- Retrieve source passages on demand.
- Preserve raw evidence and source links; summaries are navigation aids, not substitutes for source records.
- Do not compress away dissent, failed attempts, unresolved risks, or decision provenance.
- Include timestamps, commit references, and status to prevent stale context being mistaken for current truth.

### 4.4 Memory quality controls

Every durable record should have a unique ID or stable path, record type, status, created/updated date, authoring role, source/evidence references, related decision/work-item IDs, and supersession links when applicable.

A memory update is complete only after the repository write succeeds and the resulting commit is confirmed. Never claim a record was saved based only on drafting it in chat.

## 5. Agent-loop engineering

### 5.1 Finite workflow, not an informal conversation loop

ReAct demonstrates the value of interleaving reasoning with environment actions and observations. For engineering work, the useful pattern is:

**Inspect → Hypothesize → Act → Observe → Verify → Record**

Implement this as explicit workflow states, not as an invitation to keep discussing.

Proposed state model:
1. READY: task has scope and acceptance criteria.
2. IN_PROGRESS: Implementer investigates or changes artifacts.
3. IMPLEMENTED: candidate change and evidence bundle exist.
4. REVIEW: Reviewer independently evaluates the candidate.
5. REVISION_REQUIRED: actionable blocking findings exist.
6. VERIFIED: acceptance criteria and required checks pass; no blocking review finding remains.
7. BLOCKED: required access, decision, environment, or evidence is unavailable.
8. CLOSED: final record and outcome are stored.

Only a defined event may change state. A discussion message does not advance the state.

### 5.2 Implementer loop

The Implementer should:
1. Read the task packet and authoritative repository records.
2. Inspect the actual codebase and current branch/commit.
3. Confirm scope and acceptance criteria. Ask only when unresolved ambiguity materially changes implementation.
4. Create a short plan when the task is multi-step or risky. Skip ceremony for trivial changes.
5. Make the smallest coherent change.
6. Run targeted tests, then broader relevant checks.
7. Inspect the final diff and generated artifacts.
8. Prepare an evidence bundle.
9. Hand off a candidate for review.

Evidence bundle:
- Changed files and concise diff summary.
- Tests run, exact commands, and actual outcomes.
- CI run/commit links where available.
- Known limitations and unverified assumptions.
- Reproduction steps for observed defects.
- Commit SHA or exact working-state identifier.

The Implementer must not mark work verified merely because code was written or a build command was started.

### 5.3 Reviewer loop

The Reviewer must be an adversarial but evidence-led quality gate, not a second Implementer and not a polite approval generator.

Before review, the Reviewer receives the original task and acceptance criteria, approved constraints, candidate diff and artifacts, and test/CI evidence. For the first pass, do not provide the Implementer's self-assessment or private reasoning. This reduces anchoring and encourages independent inspection.

The Reviewer must:
1. Reconstruct intended behavior from the task and approved requirements.
2. Inspect the actual diff and relevant surrounding code.
3. Search for correctness, regression, security, data-integrity, compatibility, and test-coverage risks.
4. Challenge whether tests prove required behavior rather than merely exercise changed code.
5. Re-run or independently verify important checks when tools and permissions allow.
6. Validate every finding against source or reproducible behavior.
7. Issue one unambiguous verdict.

Each finding must include severity, exact file/line or reproducible behavior, why it violates a requirement or creates concrete risk, evidence/reproduction steps, and required correction or acceptance condition.

The Reviewer must not invent defects, block on personal style preferences, demand unrelated refactors, or reopen accepted scope without new evidence.

Suggested severity policy:
- **Critical:** data loss, security compromise, destructive behavior, or severe system failure. Always blocks.
- **High:** acceptance failure, major regression, unsafe behavior, or serious correctness defect. Blocks.
- **Medium:** meaningful defect with bounded impact. Blocks when it affects required behavior or a documented invariant; otherwise record as follow-up.
- **Low:** cosmetic, optional cleanup, or nonessential suggestion. Does not block.

Reviewer verdict:
- APPROVED: acceptance criteria met and no blocking finding remains.
- CHANGES_REQUIRED: actionable blocking findings are evidenced.
- BLOCKED: verification cannot be completed because required access or evidence is unavailable.

### 5.4 Revision loop and anti-paralysis controls

A review finding must lead to a concrete correction or a documented dispute. It must not trigger an open-ended debate.

Recommended initial policy hypothesis:
- One initial implementation candidate.
- One consolidated Reviewer report.
- Up to two bounded correction/re-review cycles for the same work item.
- If still unresolved, classify the exact blocker, preserve evidence, and escalate to the Project Owner rather than generating another speculative discussion cycle.

This is a starting hypothesis, not a research-established universal optimum. Diagnostics should determine whether the cap should change.

A revision cycle counts only when the Implementer changes the candidate and provides new evidence. Rewording an explanation is not a revision. The Reviewer should consolidate related findings into one report rather than send one finding per conversational turn.

Stop when all acceptance criteria are verified and the Reviewer approves; a required dependency or authority decision is unavailable; the correction budget is exhausted; the task is out of scope or unsafe; or further work would be unrelated to the requested outcome.

## 6. Verification and engineering quality

### 6.1 External evidence outranks verbal confidence

Practical verification layers:
1. Deterministic unit tests.
2. Integration and regression tests.
3. Static analysis, linting, type checks, and security scans where relevant.
4. Build and packaging checks.
5. CI results tied to the exact commit.
6. Runtime/device/manual verification for behaviors CI cannot establish.
7. Independent code review.
8. Explicit acceptance-criteria mapping.

A green build is not proof of correct behavior. A successful CI workflow is not proof that a feature works on a physical device. Evidence must be described at the level it establishes.

### 6.2 Test-first and regression protection

Where behavior can be tested, write or identify a failing test before implementing the fix. Confirm it fails for the expected reason, implement the smallest change, and confirm it passes. Add regression tests for defects so the same failure is less likely to return.

For work that cannot be automated, specify the manual verification procedure and record its actual result. Do not report unperformed manual checks as passed.

### 6.3 Self-critique is not verification

Research on intrinsic self-correction finds that models can fail to improve, or even degrade, without external feedback. Stechly et al. report that sound external verification improves results in studied reasoning/planning settings, while self-critique can cause performance collapse. Huang et al. similarly document limits to self-correction without external feedback.

For HEI:
- Use model critique to generate candidate checks, not certify correctness.
- Prefer executable tests, static tools, source inspection, and reproducible evidence.
- If no external verifier exists, label the conclusion unverified or partially verified.
- Never let the same unsupported assertion serve as both implementation claim and proof.

## 7. Alternatives and complements to prompt engineering

Prompt engineering should be one layer in a broader improvement strategy.

| Method | What it improves | HEI value | Main limitation |
|---|---|---|---|
| Better prompts | Role clarity, instruction adherence, output consistency | High | Cannot enforce actions or prove correctness |
| Context retrieval/RAG | Current repository knowledge and decisions | Very high | Retrieval can miss or surface stale/irrelevant records |
| Persistent structured state | Continuity, traceability, resumability | Very high | Requires disciplined updates and provenance |
| Tool integration | Real code changes, tests, CI, Git operations | Very high | Permissions, tool failures, unsafe actions need controls |
| Execution feedback | Grounded iteration from tests and runtime | Very high | Only as good as tests and environment |
| Independent review | Additional defect-detection paths | High | Correlated model errors and false positives remain possible |
| Static analysis and deterministic validators | Repeatable checks for known defect classes | High | Cannot reason about every requirement or product behavior |
| Model routing | Match capability/cost to task difficulty | Medium–high | Requires reliable task classification and evaluation |
| Fine-tuning/adapters | Stable repeated behavior and domain-specific patterns | Later-stage option | Needs curated data, evaluation, maintenance, infrastructure |
| Preference optimization/RL | Learned trade-offs from quality feedback | Later-stage option | Requires reliable reward/feedback and more infrastructure |
| Constrained decoding/schema validation | Valid structured control messages | Medium–high | Syntax validity does not establish semantic correctness |
| Human approval | Authority and judgment for consequential decisions | Essential at defined boundaries | Should not substitute for routine agent execution |

Recommended investment order:
1. Build the state machine, evidence contract, and GitHub memory.
2. Establish reproducible tests and independent review.
3. Improve context retrieval and stale-record handling.
4. Tune prompts using a fixed evaluation set.
5. Add specialist tools and model routing where measured bottlenecks justify them.
6. Consider fine-tuning or preference optimization only after enough high-quality examples and stable evaluation data exist.

## 8. Proposed HEI architecture

This is a research recommendation, not yet approved policy.

### 8.1 Five functional layers

**Layer A — Governance and task definition**
- Project Owner authority.
- Approved charter and decision register.
- Task intake and acceptance criteria.
- Permission and escalation boundaries.

**Layer B — Context and memory**
- GitHub as canonical durable memory.
- Task-specific context retrieval.
- Source and commit provenance.
- Historical failure lessons and decision status.

**Layer C — Agent execution**
- Implementer contract.
- Reviewer contract.
- Tool registry and permission rules.
- Explicit state machine and bounded iteration budget.

**Layer D — Verification**
- Test commands and results.
- CI and artifact evidence.
- Static checks and manual verification.
- Independent review and defect adjudication.

**Layer E — Diagnostics and learning**
- Independent diagnostic routine.
- Append-only run records.
- Metrics and failure taxonomy.
- Proposed changes to prompts/processes, requiring approval before becoming policy.

### 8.2 Work-item lifecycle

INTAKE → CONTEXT_READY → IMPLEMENTING → CANDIDATE_READY → REVIEWING

From review:
- APPROVED → VERIFIED → CLOSED
- CHANGES_REQUIRED → IMPLEMENTING (bounded correction cycle)
- BLOCKED → OWNER_ESCALATION

Every transition should record work-item ID, prior and new state, timestamp, actor, evidence/commit references, reason, and attempt/review-round counters.

### 8.3 Separation of duties

- Implementer may propose that a change is ready; it cannot approve its own work.
- Reviewer may approve or reject against criteria; it cannot silently expand scope or take over implementation.
- Diagnostic routine may measure and report; it cannot rewrite policy or direct either agent.
- Project Owner resolves authority questions and approves governance changes.
- A deterministic orchestrator may enforce state transitions and budgets without becoming a third AI agent.

## 9. Evaluation framework for HEI

Do not evaluate HEI by comparing it to a single AI working alone. Evaluate whether HEI reliably satisfies its own engineering requirements and whether failures are understood and reduced over time.

### 9.1 Outcome metrics
- Acceptance completion rate.
- Verified completion rate with independent approval and required evidence.
- Escaped defect rate after verification/closure.
- Regression rate.
- Reopen rate.
- Evidence completeness and traceability.

### 9.2 Iteration and speed metrics

Record separately:
- Implementer response count.
- Reviewer response count.
- Total agent responses per work item.
- Implementation attempts/candidates.
- Review rounds.
- Correction cycles.
- Time from intake to first candidate.
- Time from intake to verified completion.
- Time spent blocked.
- Tool calls, failures, and retries.
- Token/cost/latency where available.

**Response count:** one agent message submitted as part of a work item. Tool calls within one agent turn are recorded separately and are not silently counted as separate responses.

**Review round:** one Reviewer verdict on a distinct candidate. Rephrased discussion without a new candidate is not a new review round.

**Correction cycle:** one Implementer response to an evidenced blocking verdict, resulting in a changed candidate and new evidence.

### 9.3 Defect-resolution metrics
- Responses until the first verified fix.
- Review rounds until approval.
- Correction cycles until the first candidate with no known blocking defects.
- Later defects discovered after that candidate.
- Defect recurrence count and time to recurrence.
- Defect severity and root-cause category.
- Whether a regression test was added.
- Whether the defect was prevented in later work.

Avoid claiming a version is absolutely bug-free. Use **first verified candidate**: the earliest candidate that passes defined tests, satisfies acceptance criteria, and has no unresolved blocking review findings. Later defects can still be discovered and must be recorded.

### 9.4 Anti-paralysis metrics
- Responses with no artifact, action, result, state change, or blocker.
- Repeated hypotheses without new evidence.
- Repeated requests for already available information.
- Review findings reopened without new evidence.
- Cycles exceeding the configured budget.
- Time between an actionable finding and the next implementation action.
- Percentage of tasks completed within the iteration budget.

### 9.5 Reviewer quality metrics
- Confirmed defect precision.
- Defects missed and discovered later.
- False-positive findings.
- Findings that cannot be reproduced.
- Blocking findings resolved per cycle.
- Reviewer agreement with independent tests and later outcomes.
- Severity calibration.

A strict Reviewer is not one that rejects everything. It catches consequential defects, explains them precisely, and avoids unsupported objections.

### 9.6 Diagnostic method
- Maintain a fixed, versioned set of representative engineering tasks and known failure cases.
- Include easy, moderate, difficult, ambiguous, regression-prone, and environment-dependent tasks.
- Repeat selected tasks to estimate variance.
- Change one major framework component at a time when practical.
- Preserve raw outputs, commits, tool logs, test results, and evaluation labels.
- Report aggregate results and per-task failure explanations.
- Do not change acceptance criteria after seeing results without recording the change.
- Do not use a model's own self-score as the sole quality measure.

## 10. Failure modes HEI must explicitly prevent

| Failure mode | Required control |
|---|---|
| Agents discuss but do not act | State machine requires artifact/action/result/blocker for progress |
| Reviewer is too lenient | Independent diff inspection, explicit severity, reproduction/evidence requirement |
| Reviewer is performatively harsh | Every blocking finding maps to criteria or concrete risk |
| Implementer claims success without proof | Evidence bundle and verification gate |
| Endless self-critique | External checks and hard iteration budget |
| Context overload | Task-specific retrieval and concise context packets |
| Stale memory | Status, timestamp, commit provenance, supersession links |
| Repeated fixes cause regressions | Regression tests and post-change suite |
| Agent repeats the same failed attempt | Failure record identifies what changed from prior attempt |
| False completion from CI | Distinguish build, test, integration, and physical/runtime verification |
| User becomes manual message router | Shared GitHub records, connected tools, structured handoffs |
| Governance drifts silently | Separate proposals from approved decisions and log changes |

## 11. Research-derived design recommendations

Not approved policy:
1. Treat HEI as a deterministic workflow harness around two specialized agents.
2. Keep the two-agent boundary: Implementer and Reviewer only.
3. Use GitHub as canonical memory, with task-specific retrieval instead of full-history prompting.
4. Make execution and evidence mandatory for completion.
5. Give the Reviewer an independent first-pass context boundary.
6. Use explicit finding severity and a single consolidated review verdict.
7. Set a provisional cap of two correction/re-review cycles before escalation.
8. Require every agent turn to advance work or state a concrete blocker.
9. Track response counts, attempts, review rounds, correction cycles, and time to first verified candidate separately.
10. Improve prompts only through repeatable evaluation, not aesthetic rewriting.
11. Prioritize tools, tests, context retrieval, and state management before fine-tuning.
12. Keep diagnostics independent from operational authority and preserve raw evidence.

## 12. Open design decisions for Project Owner

Research does not determine these HEI-specific choices:
- Whether the workflow coordinator is repository-driven procedures, a connected automation, or a small deterministic software component.
- Whether Reviewer uses the same model family or a different one when available.
- Whether two correction cycles is the right initial limit for every task class or high-risk tasks need a separate policy.
- Which categories of changes require explicit Project Owner approval before implementation or merge.
- Which diagnostic records should live directly in GitHub and which should be stored elsewhere with durable references.

These choices belong in the design phase, not silently inferred from research.

## 13. Selected sources

### Prompt engineering and instruction sensitivity
- Sclar, M. et al. (2023). *Quantifying Language Models' Sensitivity to Spurious Features in Prompt Design.* https://scispace.com/papers/quantifying-language-models-sensitivity-to-spurious-features-1dd21kndau
- He, J. et al. (2024). *Does Prompt Formatting Have Any Impact on LLM Performance?* https://scispace.com/papers/does-prompt-formatting-have-any-impact-on-llm-performance-5x3guw6evpjx

### Context engineering and memory
- Liu, N. F. et al. (2023). *Lost in the Middle: How Language Models Use Long Contexts.* https://scispace.com/papers/lost-in-the-middle-how-language-models-use-long-contexts-2a7j6e2f
- Mei, L. et al. (2025). *A Survey of Context Engineering for Large Language Models.* https://scispace.com/papers/a-survey-of-context-engineering-for-large-language-models-86bvkup7fhbs

### Agent loops and feedback
- Yao, S. et al. (2022). *ReAct: Synergizing Reasoning and Acting in Language Models.* ICLR. https://scispace.com/papers/react-synergizing-reasoning-and-acting-in-language-models-2gdkos0x
- Shinn, N. et al. (2023). *Reflexion: Language Agents with Verbal Reinforcement Learning.* https://scispace.com/papers/reflexion-language-agents-with-verbal-reinforcement-learning-242t789l
- Huang, J. et al. (2023). *Large Language Models Cannot Self-Correct Reasoning Yet.* https://scispace.com/papers/large-language-models-cannot-self-correct-reasoning-yet-2w031s7p8x
- Stechly, K., Valmeekam, K., and Kambhampati, S. (2024). *On the Self-Verification Limitations of Large Language Models on Reasoning and Planning Tasks.* https://scispace.com/papers/on-the-self-verification-limitations-of-large-language-1htwnsy8gi

### Software engineering agents and harnesses
- Jimenez, C. E. et al. (2023). *SWE-bench: Can Language Models Resolve Real-World GitHub Issues?* https://scispace.com/papers/swe-bench-can-language-models-resolve-real-world-github-3bg6nzuiiv
- Yang, J. et al. (2024). *SWE-agent: Agent-Computer Interfaces Enable Automated Software Engineering.* https://scispace.com/papers/swe-agent-agent-computer-interfaces-enable-automated-5cpgb7kq3z
- He, J., Treude, C., and Lo, D. (2025). *LLM-Based Multi-Agent Systems for Software Engineering: Literature Review, Vision and the Road Ahead.* ACM TOSEM. https://scispace.com/papers/llm-based-multi-agent-systems-for-software-engineering-3nfzqoopnexw
- Meng, Q. et al. (2026). *Agent Harness for Large Language Model Agents: A Survey.* Preprint record. https://scispace.com/papers/agent-harness-for-large-language-model-agents-a-survey-73ptxuv31dr9
- Fan, R.-Z. et al. (2026). *An Empirical Study of Harness Design for Coding Agents.* https://scispace.com/papers/an-empirical-study-of-harness-design-for-coding-agents-4hq1jkqrxhp8
- Liu, S.-M. et al. (2025). *An Empirical Study on Failures in Automated Issue Solving.* https://scispace.com/papers/an-empirical-study-on-failures-in-automated-issue-solving-bbb535rf2g5b

### Independent review
- Stone, T. (2026). *A Single LLM Is an Incomplete Code Reviewer: Evidence that Independent Review by Multiple LLM Families Recovers Code Defects Any One Model Misses.* Single-organization case study. https://scispace.com/papers/a-single-llm-is-an-incomplete-code-reviewer-evidence-that-bmjw4sjfbayf

---

**Research disposition:** Complete for initial HEI architecture design. This document does not authorize implementation or make recommendations approved HEI policy. Next step: choose the architectural approach, produce a design specification, and obtain Project Owner approval before changing the HEI operating framework.
