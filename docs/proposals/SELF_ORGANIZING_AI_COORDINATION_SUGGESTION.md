# Shouter Suggestion: Self-Organizing AI Collaboration and Timed Checkpoints

**Status: SUGGESTION ONLY — 2026-12-17**

This document records an idea for possible future consideration. It is not an approved Shouter requirement, product decision, task assignment, implementation instruction, or authorization. The current Shouter product scope and existing task boundaries remain unchanged.

## 1. Idea

Explore whether Shouter could optionally support a more fluid collaboration loop between two AI applications, rather than assuming permanent fixed roles such as Implementer and Reviewer.

The two AIs could jointly:
- clarify the objective, constraints, and acceptance criteria;
- independently generate initial approaches when creative diversity is useful, then compare and combine them;
- negotiate temporary task ownership and dependencies;
- divide work into parallel, sequential, or paired subtasks;
- share concise progress, blockers, artifacts, and evidence;
- reallocate unfinished work when one participant completes early or becomes blocked;
- challenge and verify one another's work where useful.

Responsibilities would remain explicit at the subtask level even if temporary roles change. A balanced contribution means useful, quality work, not an artificial 50/50 split or equal message counts. Independent review should remain available for high-risk or uncertain work; mutual review must not be described as blind independent review.

## 2. Brainstorming and creativity

A possible future collaboration guide or knowledge module could cover:
- clear problem framing before solution generation;
- divergent ideation before convergent evaluation;
- independent ideation or brainwriting before group discussion;
- asynchronous written exchange, elaboration, and combination of ideas;
- evaluation against requirements, feasibility, cost, risk, reversibility, and evidence;
- stopping rules and recording rejected alternatives.

This should be used selectively. Routine, well-specified tasks do not need a brainstorming ceremony.

## 3. Dynamic work allocation

A shared coordination record could track:
- task and subtask identifiers;
- objective, acceptance criteria, and dependencies;
- ready/active/blocked/done-unverified/verified states;
- temporary owner and contributors;
- latest progress evidence and artifact/version;
- blocker, next action, estimated effort, checkpoint, and reassignment history.

Possible reassessment actions include a short extension, targeted assistance, splitting a separable remainder, paired work, reassignment, or escalation. No silent takeover or competing edits.

## 4. Timed checkpoints

LLMs should not be treated as reliable clocks. An AI may suggest effort and uncertainty, but an external scheduler should measure elapsed wall-clock time and trigger a checkpoint.

A possible loop:
1. Agree on subtasks and an uncertain effort estimate.
2. Record actual start time and schedule a checkpoint.
3. At the checkpoint, make current shared status and messages available to both AIs.
4. Each AI reports completed (with artifact/evidence), in progress, blocked/needs help, or unavailable.
5. Jointly decide whether to extend briefly, assist, split, pair, reassign, or escalate.
6. Schedule another checkpoint only when useful; avoid constant polling.

A checkpoint is a coordination opportunity, not a hard deadline, forced interruption, failure verdict, or proof of task completion. If an AI is actively generating, the event may need to wait for a safe input boundary. Missing responses should remain UNKNOWN/UNRESPONSIVE rather than being treated as completion or failure.

## 5. Shouter boundary

This idea is substantially broader than Shouter's currently recorded lightweight notification and reactivation purpose. It must not silently expand Shouter into a general workflow manager, autonomous diagnostics system, or recovery platform.

No change is proposed to the current Shouter command contract, master ON/OFF behavior, Auto Follow behavior, Chrome/Android platform targets, or existing task acceptance boundaries. Any future adoption would need a separate explicit Owner decision, scope assessment, qualification, and authorization through the applicable process.

## 6. Research starting points

- DynTaskMAS (2025): dynamic task graphs, dependency-aware scheduling, and asynchronous completion/availability/failure events. https://arxiv.org/abs/2503.07675
- LATTE (2026 preprint): shared evolving coordination graph, assignment/claim/completion/release/verification operations, and straggler handling. https://arxiv.org/abs/2605.06320
- AI-Augmented Brainwriting (2024): LLM support for divergent ideation and convergent evaluation; transfer to software work needs validation. https://arxiv.org/abs/2402.14978
- Enhancing Collaborative Ideation in Organizations (2018): review of independent ideation, written exchange, problem framing, and idea combination. https://pmc.ncbi.nlm.nih.gov/articles/PMC6204394/
- Can LLMs Perceive Time? (2026 preprint): reports substantial errors in model self-duration estimates and motivates external timing and historical calibration. https://arxiv.org/abs/2604.00010
- In Search of Lost Time (2026 preprint): examines the gap between temporal-rule knowledge and runtime prediction/action. https://arxiv.org/abs/2611.10536

SciSpace successfully returned a multi-agent collaboration search and a seven-paper comparison table. Searches for creativity and time research, plus later fetch/extraction requests, remained intermittently unavailable. SciSpace cross-checking is therefore partial, not complete.

## 7. Validation questions if the idea is ever adopted

- Does this improve useful output and quality compared with fixed-role or single-agent baselines?
- What is the minimum shared state needed without adding needless complexity?
- How are duplicate, delayed, missed, or out-of-order coordination messages handled?
- How are active generation, app closure, offline state, scheduler delay, and process death handled?
- How are shared artifacts isolated and integrated safely?
- What measured coordination overhead, idle time, duplicated work, and integration failures result?

**Current disposition: recorded for consideration only. No implementation, testing, scope expansion, or product adoption is authorized by this suggestion.**


## 8. Research update — 2026-12-17

**Research status:** Firecrawl paper search and full-text inspection expanded the evidence base. SciSpace successfully returned a multi-agent collaboration search and a seven-paper comparison table. SciSpace searches for creativity and time research, plus later fetch/extraction requests, remained intermittently unavailable. Therefore the SciSpace cross-check is partial, not complete.

### 8.1 When multi-agent collaboration helps — and when it hurts

- **Capable language models can outgrow the benefits of collaboration** (Kim et al., *Nature Machine Intelligence*, published 24 July 2026): a controlled comparison across 260 configurations, six benchmarks, five architectures and three LLM families found that the single-agent baseline's capability was the strongest predictor of whether multi-agent coordination helped or hurt. The paper reports a practical capability-saturation threshold that predicted the direction of the coordination effect in 94% of validation configurations on SWE-bench Verified and Terminal-Bench. This argues against adding a second agent by default. https://www.nature.com/articles/s42256-026-01268-y
- **LATTE / Improving the Efficiency of Language Agent Teams with Adaptive Task Graphs** (Mieczkowski et al., 2026 preprint): 300 trials across three collaborative tasks, two base models and five coordination structures. LATTE reported aggregate accuracy of 80%, versus 70% for Leader-Worker, 74% decentralized, 58% static and 34% MetaGPT; aggregate wall-clock time was 3.5 minutes versus 5.9, 3.7, 6.0 and 11.5 minutes respectively. It also reported lower token use and fewer conflicts. Its useful mechanism is not unrestricted rolelessness: it combines a lead that serializes shared-state decisions with workers that can claim ready tasks, discover subtasks and release/reassign stragglers. The authors warn that graph-initialization overhead may outweigh benefits on short or simple tasks, and their test domains were limited. https://arxiv.org/abs/2605.06320
- **DynTaskMAS** (Yu, Ding & Sato; ICAPS 2025 conference-paper version): dynamic task graphs and asynchronous parallel execution were evaluated on multi-agent workloads. The paper reports 21.3–33.0% execution-time reductions as task complexity rose, resource utilization increasing from 65% to 88%, and throughput scaling to 3.47× with four times as many agents. This supports dependency-aware asynchronous scheduling in complex workloads, but does not demonstrate that two consumer AI apps need a task-graph engine. https://arxiv.org/abs/2503.07675
- **Multi-Agent Teams Hold Experts Back** (Pappu et al., 2026 preprint): self-organizing teams underperformed their strongest member by 6.3–41.1% on the reported ML benchmarks. The authors attribute this to integrative compromise: teams average expert and non-expert views instead of weighting expertise. This is a warning against treating consensus or equal contribution as the objective. https://arxiv.org/abs/2602.01011
- **MultiAgentBench** (Zhu et al., 2025 preprint): in its research scenario, group discussion scored worst among the tested planning strategies, while cognitive evolving planning performed better; performance also degraded when iteration counts became excessive. This reinforces that more discussion is not a proxy for better collaboration. https://arxiv.org/abs/2503.01935

**Synthesis:** Evidence supports adaptive allocation when tasks are complex, separable and dependency-rich, but it does not support universal multi-agent collaboration or unrestricted self-organization. A promising middle ground is temporary task roles plus explicit task ownership, dependency state, controlled shared-state updates and selective verification. The role may change; responsibility for each active subtask must not become ambiguous.

### 8.2 Brainstorming and idea diversity

- **Timing Matters** (Qin et al., CHI 2025): a controlled experiment with 60 participants compared LLM assistance from the beginning with assistance after independent ideation. Introducing the LLM after independent ideation reduced similarity to AI-generated ideas and improved perceived autonomy, ownership and creative self-efficacy. The increase in idea quantity was only marginal (p = 0.063), so that outcome should not be overstated. The task was a relatively simple writing/idea-generation exercise. https://arxiv.org/abs/2502.06197
- **Partnering with Generative AI** (Maier, Schneider & Feuerriegel, CHI 2026): a randomized controlled study with 486 participants and a separate 640-participant validation compared model-led rewriting with reflective, human-led interaction. Reflective suggestions/questions improved idea quality while preserving diversity and ownership; model-led rewriting improved quality but reduced diversity and perceived ownership. This favors AI as a thought partner that elicits and extends reasoning rather than replacing it. https://arxiv.org/abs/2510.23324
- **AI-Augmented Brainwriting** (Shaer et al., CHI 2024): the group-AI brainwriting session involved 16 undergraduate HCI design students in one course and one 70-minute task. Participants generated ideas independently before reviewing shared ideas and using GPT-3 to extend them. The work supports feasibility and gives a structured method, but its small, novice, single-domain sample limits generalization. https://arxiv.org/abs/2402.14978
- **How AI Ideas Affect the Creativity, Diversity, and Evolution of Human Ideas** (Ashkinaze et al., Collective Intelligence 2025): a dynamic experiment with 800+ participants across 40+ countries found that high exposure to AI-generated examples increased collective idea diversity but did not improve the creativity of individual ideas. This concerns human idea exposure, not AI-agent teamwork, so it is supporting context rather than direct evidence for the proposed two-AI process. https://arxiv.org/abs/2401.13481

**Synthesis:** For tasks where novelty matters, the best-supported candidate sequence is independent first-pass generation, then structured exchange and expansion, then evidence-based convergence. Do not make brainstorming mandatory for routine, well-specified tasks. Do not equate agreement with novelty or quality.

### 8.3 Time estimation and checkpoints

- **In Search of Lost Time: Temporal Competence in Large Language Models** (Liu et al., 2026 preprint): across 269 agent-task pairs, models estimating other agents' runtimes substantially underestimated duration; median observed runtimes were about 9×, 13× and 49× the respective model estimates. The paper also reports weak or negative ability to rank which agentic tasks would take longer. https://arxiv.org/abs/2611.10536
- **Can LLMs Perceive Time?** (Garikaparthi, 2026 preprint): a different experimental setup found pre-task estimates overshooting actual durations by 4–7×, with near-chance performance on deliberately counter-intuitive task-pair ordering. The direction of error differs across settings, which is itself evidence against trusting model-generated duration estimates as clocks. https://arxiv.org/abs/2604.00010
- Android's official background-task guidance recommends selecting an API according to whether work is deferrable, event-driven or user-visible. On Android 12+, inexact alarms can be delayed by up to an hour under normal conditions, and battery-saving modes can delay them further; exact alarms are restricted and permission-dependent. https://developer.android.com/develop/background-work/background-tasks · https://developer.android.com/develop/background-work/services/alarms
- Chrome's alarms API can schedule future events, but delivery can be delayed arbitrarily; an alarm does not wake a sleeping device. Persistence across browser sessions is version-dependent, and service-worker startup should check/recreate alarms where required. https://developer.chrome.com/docs/extensions/reference/api/alarms

**Synthesis:** Use an external clock for elapsed time, not an LLM's subjective estimate. Treat checkpoints as soft coordination opportunities, not exact deadlines. A missed checkpoint or absent app response must remain unknown/unresponsive, not be interpreted as task completion. Android/Chrome background scheduling cannot be assumed to provide precise real-time delivery.

### 8.4 Implications for Shouter — research conclusion, not a product decision

The research does **not** justify turning current Shouter into a general multi-agent task manager. Its recorded product purpose is lightweight command-driven notification and reactivation. The full proposal would add task decomposition, shared task state, role negotiation, message routing, arbitration, status capture, verification and scheduling. That is a substantial scope expansion, not a small timer feature.

If the Owner ever chooses to investigate this separately, a bounded experiment should first run outside the Shouter product:
1. Compare single-agent, fixed-role two-agent and self-organizing two-agent approaches on the same small set of tasks.
2. Include both routine tasks and complex tasks with independent subtasks; do not assume one architecture wins on both.
3. For creative tasks, compare immediate AI exposure with independent-first ideation and reflective exchange.
4. Use an external timer and record actual elapsed time; compare fixed checkpoints with event-triggered reassessment.
5. Measure output quality, task success, defects, diversity/novelty, token/call cost, wall-clock time, idle time, duplicated work, integration conflicts, reassignment outcomes and missed/delayed events.
6. Only after evidence exists, decide whether Shouter should provide a narrow notification/trigger capability or whether the broader coordination concept belongs in a separate product.

**Disposition remains unchanged:** suggestion only; not adopted, not an approved requirement, not an implementation instruction, and not an authorization. No code, Shouter task scope, command contract, HEI governance or existing task acceptance boundary is changed by this research update.
