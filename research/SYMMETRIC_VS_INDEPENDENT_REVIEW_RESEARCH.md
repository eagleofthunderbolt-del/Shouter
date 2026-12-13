# Research: Symmetric Two-Agent Coding and Reciprocal Review vs Independent Review

**Record type:** Comparative research synthesis  
**Date:** 2026-12-14  
**Status:** Research complete; recommendations are proposals, not adopted HEI policy  
**Project:** Hooker Engineering Intelligence (HEI)  
**Research question:** Does the proposed symmetric model, in which both agents code their own solution and review the other's, offer a better engineering design than using a genuinely independent reviewer? What safeguards and task-routing rules are supported by current evidence?

## 1. Executive conclusion

The user's symmetric approach is viable as an operating model, but its strongest assumption is not established: **two agents that both implement the same task and then review each other's work are not automatically two independent engineering minds.**

Current evidence supports four conclusions:

1. **A second reviewer can find defects the first reviewer misses, but the benefit depends on reviewer capability and the specific writer-reviewer pairing.** A recent controlled study found partial complementarity between same-model fresh-context review and cross-model review, but the evidence is based on a small planted-error benchmark and has important methodological limitations.
2. **Different models can still share failure modes.** A 2026 study of 224 programming problems across 12 models found correlated failures even across different models. Multiple implementations produced much less reliability gain than an independence assumption would predict.
3. **Review is not symmetric by default.** In a controlled 116-task experiment, one model reviewing another improved correctness, while the reverse pairing made the stronger writer's output worse. The authors attribute this partly to capability differences and harmful rewrites. This is evidence against assuming that both directions of reciprocal review are equally useful.
4. **More agents and more review rounds do not automatically improve quality.** Studies report cases where multi-agent review underperforms simpler approaches, redundant reviewers amplify agreement without validation, and prolonged review loops create substantial overhead.

**Bottom line:** Do not reject the symmetric two-agent architecture. Reject the assumption that symmetry guarantees independence, neutrality, or equal review value. HEI should be symmetric in agent capability and authority, but asymmetric in task assignment when the evidence, task risk, or demonstrated capability calls for it.

The most defensible design is a **symmetric pair with dynamically assigned work-item roles, cold independent review, executable verification, and selective parallel implementation**. This does not require a permanent third operational AI agent. A second member of the pair can serve as the independent reviewer for a specific artifact if it did not author or shape that artifact. However, if both agents have independently implemented the same task, neither is a fully neutral reviewer of the other's solution: each has a competing solution and may be anchored to it.

## 2. Definitions: three designs that must not be confused

### A. Symmetric parallel implementation with reciprocal review

- Agent A independently implements solution A.
- Agent B independently implements solution B.
- A reviews B; B reviews A.
- Both submit evidence and review findings.
- A deterministic process or Project Owner selects the accepted candidate using requirements, tests and risk evidence.

This is the user's proposed direction when both agents code their own solution for the same work item.

### B. Symmetric agents with one author and one independent reviewer per work item

- Agent A implements the work item.
- Agent B, who did not author or materially shape it, reviews A's actual diff in a fresh context.
- On another work item, the responsibilities can reverse.

This preserves symmetric agent capability and authority while creating stronger independence for each individual review. It does not require permanent Implementer/Reviewer identities.

### C. Separate third-party independent reviewer

- One or both agents implement.
- A separate reviewer, not involved in implementation, examines the artifact and evidence.

This can provide greater separation, especially if it uses a different model family or provider. But adding a third operational agent increases cost and coordination and is not proven necessary. HEI's existing constraint of exactly two operational agents does not require this architecture.

**Important distinction:** Independence is a property of the review process and information exposure, not simply the number of agents or whether the agents have different names.

## 3. Evidence review

### 3.1 Failure independence in independently generated code

**Nogueira et al. (2026), “A Systematic Methodology for Evaluating Failure Independence in LLM-Generated Code.”**  
[arXiv:2607.02808](https://arxiv.org/abs/2607.02808)

The study examined 224 programming problems, 12 models, five languages and three prompting strategies. It measured structural diversity, behavioral failure overlap and shared root causes.

Key findings reported by the paper:
- Implementations from the same model were highly similar.
- Different models produced more diverse implementations, but their failures still overlapped substantially more than statistical independence would predict.
- Across five implementations, average reliability increased from 0.88 to 0.91, capturing less than half the gain that independence would have allowed.
- The reported reliability gain fell below 0.3 of the independence-expected gain for ensembles built from the same model.
- Manual fault analysis found that apparently different failure patterns could share the same underlying cause.

**Relevance to HEI:** If both agents independently code the same task, two different-looking solutions should not be treated as independent confirmation. The study is about generated implementations and N-version reliability, not reciprocal code review directly. It nevertheless undermines the assumption that parallel implementations automatically diversify failure modes.

**Limitations:** This is a recent preprint, not a universal result for all models or repository tasks. It evaluates standalone programming problems, not the complete Hooker development workflow. Its results justify measuring diversity and correlated failures, not assuming all model pairs behave alike.

### 3.2 Does a second model actually improve review?

**Song (2026), “When Does a Second Model Help? Cross-Model Review in LLM Verification.”**  
[arXiv:2610.01471](https://arxiv.org/abs/2610.01471)

The study reports 30 artifacts containing 150 planted errors, 10 review conditions and 900 review sessions. It compares same-model review in a fresh context with review by a different model.

Key reported results:
- Cross-model and same-model fresh-context review found partly different errors; their finding overlap was reported as Jaccard 41.2%.
- One same-model fresh-context review plus one cross-model review matched 56.7% of planted errors, compared with 42.7% for two same-model fresh-context reviews; the reported adjusted p-value was .006.
- The mixed pair was not significantly better than two reviews by the top-tier cross-model reviewer.
- A lightweight cross-model reviewer did not outperform same-model review.
- Reviewer capability and model identity were confounded: each capability tier was represented by a single reviewer model.

**Relevance to HEI:** A second reviewer can add complementary detection, and a different model may help. But model diversity alone is not enough; capability matters. A strong independent reviewer may be more valuable than a weak reviewer from another provider.

**Limitations:** The benchmark uses planted errors in 30 artifacts, not naturally occurring repository defects. The artifacts were generated by one model. Some same-model baseline records lacked raw outputs or had provenance concerns; one run was excluded. The data is in Korean, and the matching procedure may favor some output styles. This is a useful directional study, not conclusive proof that cross-model review is generally superior.

### 3.3 Reciprocal review is not necessarily symmetric

**Xiang et al. (2026), “Cross-Model LLM Code Review: Should you use Claude to review Codex or vice versa?”**  
[arXiv:2607.21656](https://arxiv.org/abs/2607.21656)

The study tested six writer/reviewer conditions on 116 hard and medium LiveCodeBench tasks using Claude Opus 4.7 and Codex GPT-5.5. The reviewer received the task and draft but could not execute tests.

Reported results:
- Codex-written drafts: pass rate increased from 71.6% to 89.7% when reviewed by Claude (+18.1 percentage points).
- Codex self-review increased the pass rate to 84.5%.
- Claude-written drafts had a 91.4% baseline. Claude self-review left that unchanged.
- Codex reviewing Claude's drafts reduced pass rate to 82.8% (-8.6 percentage points).
- The paper describes cases where a reviewer made a harmful rewrite of a working solution rather than preserving it and making a local correction.

**Relevance to HEI:** The same review protocol can help in one direction and harm in the other. Agent symmetry should not force reciprocal review to be treated as equally valuable. A reviewer should first establish whether intervention is justified, preserve a passing implementation unless evidence requires a change, and have every proposed correction tested.

**Limitations:** Only one model pair was studied. Tasks were self-contained Python programs, not multi-file Android repositories. Reviewers could not execute tests. The result is not a universal ranking of models or proof that one provider is always a better reviewer. It does establish that the direction of review can matter.

### 3.4 More complex multi-agent review can underperform simpler review

**Li, Dam and Ahmed (2026), “When Single Agent Is Enough: Rethinking Multi-Agent Systems for Automated Code Review.”**  
[arXiv:2611.23283](https://arxiv.org/abs/2611.23283)

The paper compares single-agent and multi-agent code-review approaches on 328 Java review instances. It reports that single-agent approaches sometimes outperform the more complex multi-agent approaches. For example, one single-agent method produced 55.8% accurate and 94.7% valid review comments, compared with 48.6% accurate and 89.3% valid comments for a multi-agent reviewer system. The ReAct single-agent and multi-agent approaches had mixed results, with the single-agent version producing substantially more valid comments.

**Relevance to HEI:** Adding agents and role complexity is not itself a quality improvement. The workflow must demonstrate that the additional agent contributes useful, non-duplicative findings.

**Limitations:** The study is limited to Java and its dataset and evaluation setup. Some quality measures use LLM-as-judge methods; the authors report moderate-to-strong correlations with human annotations for the judges. It does not directly test the user's exact reciprocal implementation model.

### 3.5 Reviewers can share blind spots and generate false positives

**Kumar, Bararia and Raj (2026), “Bigger Isn't Always Better: A Comparative Evaluation of LLMs for Automated Code Review.”**  
[arXiv:2606.15689](https://arxiv.org/abs/2606.15689)

The study evaluated five models on 150 review samples: 100 synthetic mutation-injected bugs and 50 real pull-request samples. It reports a substantial synthetic-to-real gap: the best model's F1 was 0.847 on synthetic cases and 0.066 on real pull requests. In its model-union experiment, combining the findings of two reviewers did not improve F1; false positives increased without enough additional true positives. It also reports cases where every evaluated model missed the same issue.

**Relevance to HEI:** A reviewer report is not proof of a defect, and agreement between reviewers is not proof that the code is correct. Findings need reproduction or direct evidence. Real repository review is much harder than detecting planted, localized bugs.

**Limitations:** The real-PR sample is small, some annotations were automatically extracted rather than fully human-labelled, and the study's judge and prompt choices create possible bias. Treat its numerical estimates as preliminary.

### 3.6 Multi-agent agreement can become affirmation rather than verification

**Tian and Zhang (2024), “Collaboration Dynamics and Reliability Challenges of Multi-Agent LLM Systems in Finite Element Analysis.”**  
[arXiv:2408.13406](https://arxiv.org/abs/2408.13406)

Across 1,120 controlled trials, the authors report that a coder-executor-critic configuration was the only tested configuration to produce physically and visually correct solutions for the studied tasks. Adding redundant reviewers reduced success rates. They observed affirmation bias, with rebuttal agents agreeing with incorrect outputs in 85–92% of cases, and cases where executable code passed despite being physically incorrect.

**Relevance to HEI:** A reviewer must challenge evidence and requirements, not merely respond to the other agent's reasoning. A passing build is not sufficient if the required behavior is wrong.

**Limitations:** The study concerns finite-element engineering workflows, not software code review in an Android project. Its findings are useful warnings about collaboration dynamics, not direct estimates of HEI performance.

### 3.7 Independent review needs a reliable execution contract

**Xu and Chen (2026), “Cross-Provider Review as a Runtime Contract for Coding Agents: A Controlled Pilot and Fault-Injection Study.”**  
[arXiv:2610.10961](https://arxiv.org/abs/2610.10961)

A controlled pilot on 20 paired development turns found material reviewer findings in 8 turns. The authors explicitly state that this does not establish a general material-finding rate or prove a causal improvement in final software quality. Fault-injection testing exposed false-success paths where partial input or failed reviewer execution could be mistaken for a completed review. The study emphasizes recording complete input delivery, reviewer process status, semantic output and durable per-attempt evidence.

**Relevance to HEI:** A review call must not be counted as successful merely because an agent returned text or a process exited. The system needs to prove that the reviewer received the full artifact and requirements, actually completed the review, and returned a valid verdict.

**Limitations:** The pilot is small, agent-authored and not independently audited by humans. Its findings concern review-runtime correctness more than review effectiveness.

### 3.8 Independent reviewer workflows can still suffer from long review tails

**Liu et al. (2026), “Humanize: Judgement Engineering for Agentic Coding.”**  
[arXiv:2610.08900](https://arxiv.org/abs/2610.08900)

This paper describes a builder/reviewer workflow with a reviewer from another vendor and mechanically enforced gates. Its analysis of 118 public postmortems reports recurring problems with review tails, convergence and over-claiming. It reports that 45 postmortems described builders claiming more than they had done, 80 described review-tail problems, and 76 described convergence problems. In reports that separated rounds by phase, roughly two-thirds of rounds occurred after implementation had been accepted.

**Relevance to HEI:** Independent review does not solve analysis paralysis. Review findings should be batched, correction cycles bounded, and the stop condition mechanically clear.

**Limitations:** The postmortem analysis is observational and largely self-reported. It is not a controlled comparison showing that the workflow outperforms alternatives.

## 4. Comparative assessment

| Dimension | Symmetric parallel coding + reciprocal review | One author + independent reviewer | Separate third-party reviewer |
|---|---|---|---|
| Independent implementation diversity | Potentially high, but correlated failures remain | One implementation path | Depends on whether one or two implementations are produced |
| Review neutrality | Weaker: each reviewer has a competing solution | Stronger if reviewer has no implementation role or prior reasoning | Potentially strongest if genuinely isolated |
| Defect detection | Potentially complementary; not guaranteed | Can expose author blind spots | Can expose blind spots, depending on capability and independence |
| Risk of reviewer defending own design | Elevated | Lower | Lower |
| Cost and latency | Highest if both build full solutions | Lower | Higher if a third model is added |
| Integration complexity | High if both solutions are to be combined | Lower | Depends on implementation arrangement |
| Risk of harmful rewrites | Both agents may advocate their own approach | Still possible, but easier to control | Still possible, but easier to control |
| Suitability for small changes | Often wasteful | Strong default | Usually unnecessary |
| Suitability for high-risk changes | Useful when independent alternatives have value, but needs strong tests | Strong review gate | Useful when stakes justify extra cost |
| Need for objective tests | Essential | Essential | Essential |

This table is a reasoned synthesis, not the result of a single head-to-head trial of all three designs.

## 5. What the evidence means for the user's approach

### Strengths

- Two capable agents can independently investigate and produce alternatives.
- Reciprocal review creates an explicit obligation for each agent to scrutinize work other than its own.
- The design avoids permanently reducing one agent to a narrow reviewer identity.
- It can reveal differences in assumptions, implementation strategies and test coverage.
- It preserves the user's intended two-agent operating model.

### Weaknesses and unresolved risks

1. **Reviewer neutrality is compromised when both agents have competing implementations.** Each agent has an incentive, even without conscious intent, to prefer its own architecture or interpret the other's design more harshly.
2. **Shared requirements can create shared blind spots.** Both agents may misunderstand the same requirement or omit the same edge case.
3. **Different code is not necessarily independent code.** Different syntax or architecture can still encode the same faulty assumption.
4. **Reciprocal review may create false confidence.** Two approvals are not two independent proofs if the reviewers share context, assumptions or test gaps.
5. **The final selection problem is unresolved.** If both implementations pass tests, HEI needs a documented way to select one. Merging both by default is dangerous.
6. **The cost can become disproportionate.** Two complete implementations plus two reviews plus integration can consume more effort than the task warrants.
7. **A reviewer can make a correct solution worse.** Every reviewer-proposed edit must be treated as a candidate change and re-tested, not accepted because the reviewer sounds confident.

## 6. Recommended HEI design hypothesis

This is a proposal for evaluation, not adopted policy.

### 6.1 Preserve symmetry at the agent level

Both agents retain the capability and authority to investigate, design, code, test, implement and review. Work-item assignments are dynamic. No permanent Implementer or Reviewer identity is required.

### 6.2 Use a task-routing policy

**Low-risk, localized change**
- One agent implements.
- The other performs a cold, independent review.
- Run the required automated checks.
- Do not duplicate the whole implementation without a specific reason.

**Medium-risk or ambiguous change**
- Both agents independently analyze the requirement and propose approaches before seeing each other's solution.
- Select an implementation owner for that work item.
- The other agent reviews the actual diff in a fresh context.
- Use tests to adjudicate disagreements.

**High-risk, architectural or safety-sensitive change**
- Both agents may independently produce implementation candidates or independently analyze the design.
- Keep the candidates separate.
- Compare them against the same acceptance criteria and tests.
- Select one candidate or a carefully specified combination.
- Have the non-author review the selected artifact without seeing the author's rationale or self-assessment.
- Require stronger integration, regression and device/runtime verification.
- Escalate unresolved safety or requirement decisions to the Project Owner.

This routing is a proposed design. It should be adjusted only after HEI collects real task outcomes.

### 6.3 Make review independence operational

For a review to count as independent:
- Reviewer receives the original task, approved requirements, acceptance criteria, actual diff, relevant source context and test evidence.
- Reviewer does not receive the author's explanation, self-review, preferred design argument or claimed conclusion on the first pass.
- Reviewer starts in a fresh context with no prior implementation discussion.
- Reviewer inspects the actual repository state and relevant surrounding code.
- Reviewer identifies concrete findings with file/line, violated criterion, severity, evidence and reproduction or verification method.
- Reviewer can run permitted checks or request a specific check; review alone is not a substitute for execution.
- Reviewer must explicitly state when no defect is found, when evidence is insufficient, and when the review could not be completed.
- The review runtime records input completeness, model/provider identity where available, tool outcome, completion status, verdict and evidence.

If both agents have already built competing implementations, the review should be labelled **reciprocal review**, not fully independent review. This distinction matters for HEI's diagnostics.

### 6.4 Stop reviewers from making unsupported rewrites

The reviewer should:
1. Identify a concrete defect or unmet criterion.
2. Explain why the current artifact fails.
3. Propose the smallest correction that addresses the defect.
4. Preserve working structure and interfaces unless evidence requires a larger change.
5. Avoid replacing a working solution merely because it prefers another design.
6. Require the corrected candidate to pass the same relevant tests.

A review that finds no evidence of a defect should not rewrite the code for stylistic preference.

### 6.5 Use objective verification as the final authority

For Hooker, review should be supported by:
- Unit tests and regression tests.
- Integration tests where feasible.
- Static analysis and security checks where relevant.
- Build results tied to the exact commit.
- Inspection of the actual diff and generated APK/artifacts.
- Physical-device verification for behavior that CI cannot establish.
- Explicit mapping from each acceptance criterion to evidence.

A successful build is not proof of correct device behavior. A reviewer approval is not proof that tests are adequate. A green test suite is only as good as the tests' coverage of the required behavior.

### 6.6 Bound the loop

Initial proposed control:
- One implementation candidate or one bounded pair of independent candidates.
- One consolidated review report per review pass.
- Up to two correction/re-review cycles.
- After the cap, stop and classify the blocker for Project Owner decision.
- Do not count discussion, rewritten explanations or repeated self-critique as progress.

The two-cycle cap is a starting hypothesis, not a research-established optimum.

## 7. How HEI should test its own design

Do not decide this architecture by debating it indefinitely. Run a controlled pilot on real Hooker work items.

For each work item, record:
- Task risk and complexity classification.
- Whether one or both agents implemented.
- Whether the reviewer had authored or shaped the artifact.
- Whether the review was cold-context or exposed to implementation discussion.
- Number of unique valid defects found by each reviewer.
- False-positive findings rejected after reproduction.
- Defects missed and later discovered by tests, integration or device use.
- Whether review caused a regression or unnecessary rewrite.
- Tests and checks executed, with exact outcomes.
- Number of implementation attempts, review rounds and correction cycles.
- Time to first verified candidate and time to completion.
- Token/tool cost where available.
- Whether the work was blocked, accepted or reopened.

### Required metrics

| Metric | What it tells HEI |
|---|---|
| Valid defect yield | How many review findings were confirmed as real |
| False-positive rate | How often reviewers invent or misclassify defects |
| Unique defect contribution | What each review path catches that the other misses |
| Missed-defect rate | What later tests or runtime checks reveal that review missed |
| Review-induced regression rate | How often review changes make working behavior worse |
| Review usefulness by task risk | Where independent review earns its cost |
| First verified candidate | How quickly a candidate first satisfies objective checks |
| Correction cycles to verification | How many real correction rounds were required |
| Reopen/recurrence rate | Whether accepted work later fails or repeats a known defect |
| Cost per verified work item | Whether additional review effort is proportionate |
| Evidence completeness | Whether claims can be audited against actual results |

Do not use comparison against one AI working alone as the evaluation criterion. Evaluate HEI against its approved acceptance criteria and its own historical outcomes.

### Pilot design

Use matched task classes, not an uncontrolled mixture of trivial and difficult work. Where feasible, route comparable work items through:
- Symmetric parallel implementation with reciprocal review.
- One implementation with a cold independent review.
- One implementation with the other agent reviewing after shared-context exposure.

Keep the acceptance criteria and verification standards constant. Record model versions and tool configurations. Have test results and later defect discoveries serve as the primary evidence, not agent confidence or mutual approval.

Do not claim statistical superiority from a handful of tasks. Report counts and uncertainty. Accumulate evidence across enough real work items to identify recurring patterns.

## 8. Final research judgement

**The user's symmetric model is better as an agent-governance principle than as a mandatory per-task execution pattern.**

It is reasonable to require both agents to be full engineering agents and to review each other's work over time. It is not reasonable to require both to independently implement every task or to assume reciprocal reviews are equivalent to independent review.

For HEI, the strongest current hypothesis is:

> Keep two symmetric engineering agents. Assign implementation and review responsibilities dynamically per work item. Prefer one author plus one cold independent reviewer for ordinary changes. Use parallel independent implementations selectively when task risk or uncertainty justifies the cost. Require objective tests and runtime evidence to resolve disagreements. Never treat mutual approval as proof of correctness.

This preserves the user's core direction while avoiding the most serious failure in its literal interpretation: paying for two implementations and two reviews, then mistaking correlated agreement for independent verification.

**Research confidence:** Moderate for the general cautions about correlated failures, reviewer capability and the limits of multi-agent agreement; low-to-moderate for selecting a single best HEI workflow. There is no controlled study of this exact HEI architecture on Hooker, and the cited 2026 evidence includes several recent preprints with narrow benchmarks and explicit limitations. The architecture must be validated on Hooker work, not declared proven from literature.

## 9. Sources

1. Nogueira et al. (2026), [A Systematic Methodology for Evaluating Failure Independence in LLM-Generated Code](https://arxiv.org/abs/2607.02808).
2. Song (2026), [When Does a Second Model Help? Cross-Model Review in LLM Verification](https://arxiv.org/abs/2610.01471).
3. Xiang et al. (2026), [Cross-Model LLM Code Review: Should you use Claude to review Codex or vice versa?](https://arxiv.org/abs/2607.21656).
4. Li, Dam and Ahmed (2026), [When Single Agent Is Enough: Rethinking Multi-Agent Systems for Automated Code Review](https://arxiv.org/abs/2611.23283).
5. Kumar, Bararia and Raj (2026), [Bigger Isn't Always Better: A Comparative Evaluation of LLMs for Automated Code Review](https://arxiv.org/abs/2606.15689).
6. Tian and Zhang (2024), [Collaboration Dynamics and Reliability Challenges of Multi-Agent LLM Systems in Finite Element Analysis](https://arxiv.org/abs/2408.13406).
7. Xu and Chen (2026), [Cross-Provider Review as a Runtime Contract for Coding Agents: A Controlled Pilot and Fault-Injection Study](https://arxiv.org/abs/2610.10961).
8. Liu et al. (2026), [Humanize: Judgement Engineering for Agentic Coding](https://arxiv.org/abs/2610.08900).

**Research disposition:** This document is a research synthesis and proposed design guidance. It does not approve or change HEI governance, agent prompts, operating procedures or the two-agent constraint.
