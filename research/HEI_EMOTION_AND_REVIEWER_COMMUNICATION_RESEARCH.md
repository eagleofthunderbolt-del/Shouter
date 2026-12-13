# Emotion, Tone, and Communication Design for HEI Reviewers

**Status:** RESEARCH — PROPOSAL NOT APPROVED  
**Date:** 2026-12-14  
**Scope:** Communication behavior for the two symmetric HEI engineering agents, especially when either agent reviews the other's work.  
**Governance effect:** None. This document does not modify HEI policy, agent prompts, or the symmetric-agent proposal.

## Executive conclusion

HEI should not make its reviewer angry, hostile, theatrical, or emotionally manipulative. It should make both agents communicate like sharp, engaged engineering colleagues: direct, candid, understandable, constructive, and visibly invested in getting the work right.

The evidence supports three different conclusions:

1. **Code-review communication quality matters.** Empirical software-engineering research associates review usefulness with comprehensibility and politeness, and recommends constructive, empathetic review comments.
2. **Emotional wording can change LLM outputs, but it is not a dependable general-purpose performance booster.** Early EmotionPrompt research reported gains on selected benchmarks. Newer cross-domain research finds static emotional prefixes usually have small, inconsistent effects, with stronger effects in socially grounded tasks.
3. **There is no direct evidence in the reviewed literature that making an AI code reviewer emotionally expressive improves defect detection or software correctness.** HEI must test that hypothesis rather than adopt it as fact.

The strongest design is **warmth in interpersonal delivery, assertiveness in technical judgement, and emotional restraint around evidence**. Emotion should make communication easier to engage with, not change what counts as a defect.

## 1. Clarify what “add emotion” could mean

These concepts are related but not interchangeable.

- **Emotional prompting:** Put affective language in the instruction, e.g. urgency, encouragement, concern or confidence cues, to influence model behavior.
- **Expressive output tone:** Let the agent's response show enthusiasm, concern, disappointment with a defect, satisfaction with a verified fix, or urgency about a serious risk.
- **Interpersonal warmth:** Show respect, patience, collaboration and recognition of the other agent's effort without flattering it.
- **Assertiveness:** State a conclusion clearly, challenge weak reasoning, and avoid hiding important criticism behind excessive hedging.
- **Candor:** Say what is wrong, why it matters, and what evidence supports the finding.
- **Persona:** A stable communication character or role, such as a practical, sharp engineering teammate.
- **Anthropomorphism:** Claiming the model genuinely feels anger, pride, disappointment or attachment. This is not needed and should not be encouraged.

The user complaint is broader than emotional tone: the agents were too formal, too analysis-heavy, difficult to understand, and insufficiently action-oriented. Emotion alone cannot fix verbosity, jargon, weak stopping rules, or failure to execute.

## 2. Evidence from emotional prompting research

### 2.1 EmotionPrompt: promising early results, narrow interpretation

Li et al., *Large Language Models Understand and Can Be Enhanced by Emotional Stimuli* (2023), proposed adding psychological emotional stimuli to otherwise ordinary prompts.

The study tested a range of model families and benchmark tasks. The paper reports 4,545 benchmark instances across Instruction Induction and BIG-Bench, and a human evaluation involving 106 participants. It reported relative gains of 8% on Instruction Induction and 115% on BIG-Bench, and a 10.9% average improvement in human-rated generative-task outcomes across performance, truthfulness and responsibility measures.

Important qualifications:

- The large relative BIG-Bench figure is benchmark-specific and should not be read as a general 115% improvement in engineering quality.
- The evaluation was not an AI code-review study.
- The study does not establish that anger, harshness, or adversarial reviewer personas are beneficial.
- It demonstrates that affective wording can influence model outputs under some conditions, not that models experience human emotions.

Source: https://arxiv.org/abs/2307.11760

### 2.2 Newer cross-domain evidence: fixed emotional prefixes are weak and inconsistent

Zhao et al., *Do Emotions in Prompts Matter? Effects of Emotional Framing on Large Language Models* (2026, arXiv preprint), evaluated short emotional prefixes across six benchmark domains, including mathematics, medical QA, reading comprehension, commonsense reasoning and social inference.

Their main finding is more conservative: static emotional prefixes usually produce small accuracy changes. The direction varies with model and task. Socially grounded tasks show greater sensitivity than more constrained tasks. Increasing emotional intensity creates only modest additional effects. The authors report that adaptive emotion selection (EmotionRL) produces more reliable gains than using one fixed emotional tone for every prompt.

The authors explicitly limit their claims: the study focuses on short prefixes, single-turn prompting and accuracy-oriented benchmarks. It does not settle effects on multi-turn agent collaboration, code review, perceived empathy or review calibration.

Source: https://arxiv.org/abs/2604.02236

### 2.3 Emotional framing is not neutral

Gozzi and Fallucchi, *Emotional Framing in Prompts Modulates Large Language Model Performance* (2026), report experiments on five instruction-tuned open-weight models and eight SuperGLUE tasks. Joy- and apathy-framed prompts performed better than fear-framed prompts in their setup, with differences reported up to 4.5 percentage points.

This suggests that the type of emotional cue matters. It does not justify a general rule that positive emotion always helps, or that negative emotion is always harmful. The study is recent and should be treated as emerging evidence pending broader replication.

Source: https://scispace.com/papers/emotional-framing-in-prompts-modulates-large-language-model-qpsihi7jf8oq

### 2.4 Emotional framing can bias the answer

A 2025 study titled *ChatGPT Reads Your Tone and Responds Accordingly — Until It Does Not: Emotional Framing Induces Bias in LLM Outputs* varied the emotional tone of 156 prompts and reported that GPT-4's responses shifted with the framing, including a tendency to move toward neutrality or positivity when prompts were negatively framed.

This is relevant to code review: an emotionally forceful reviewer prompt could change not only the style of criticism but also the model's judgement or willingness to disagree. That is a risk to measure, not a feature to assume.

Source: https://scispace.com/papers/chatgpt-reads-your-tone-and-responds-accordingly-until-it-r6ba7dsjt3il

### Evidence assessment

The studies do not establish a universal “emotion improves intelligence” rule. The strongest defensible statement is that affective wording is a controllable input signal that can alter model behavior, with effects depending on task, model, wording and evaluation method.

## 3. Evidence from empathy and human-facing communication

Welivita and Pu, *Are Large Language Models More Empathetic than Humans?* (2024), compared four LLMs with human responses using 2,000 emotional dialogue prompts and a study involving 1,000 participants. The authors report that LLM responses were rated as empathetic more often than the human baseline in their experiment; GPT-4 had about 31% more responses rated “Good” than the human benchmark.

This supports the idea that models can generate language people perceive as empathetic. It does not show that empathy improves technical review accuracy, and the task was emotional dialogue rather than software engineering.

Source: https://arxiv.org/abs/2406.05063

## 4. The most relevant evidence: software code-review communication

### 4.1 Comprehensibility and politeness are associated with review usefulness

Turzo and Bosu, *What Makes a Code Review Useful to OpenDev Developers? An Empirical Investigation* (2023), studied 2,500 code-review comments from the OpenDev Nova project, manually categorized the comments, and combined the dataset with a developer survey and regression analysis.

The authors report that usefulness is associated not only with technical contribution (such as finding defects or suggesting improvements) but also with linguistic characteristics, particularly comprehensibility and politeness. They recommend constructive and empathetic review comments.

This is unusually relevant to HEI. The problem is not simply that the agents lack an emotional personality. Their reports are hard to understand. Clear, comprehensible and respectful criticism is directly supported by software-review research.

Source: https://arxiv.org/abs/2302.11686

### 4.2 Incivility is a real collaboration problem

Rahman, Codabux and Roy, *Do Words Have Power? Understanding and Fostering Civility in Code Review Discussion* (2024, Proceedings of the ACM on Software Engineering), surveyed 171 professional software developers. The paper reports that 56.72% had encountered workplace incivility, and 83.70% of that group experienced it at least monthly. The authors developed and evaluated a method for rewriting uncivil review comments into civil alternatives while preserving their meaning.

This does not mean criticism should be softened until it becomes useless. It means personal attacks and disrespect are not necessary for strong technical criticism.

Source: https://doi.org/10.1145/3660780

### 4.3 Actionability and readability matter

Goldman et al., *What Types of Code Review Comments Do Developers Most Frequently Resolve?* (2025 preprint), analyzed human and LLM review comments. Their findings indicate that readability-, bug- and maintainability-related comments had higher resolution rates than comments focused on design. They also note that unresolved comments may lack clarity, relevance or simplicity.

This directly reinforces the need for reviewers to make findings understandable and actionable. A clever, emotionally forceful paragraph is worthless if the author cannot tell what to change.

Source: https://arxiv.org/abs/2510.05450

## 5. What the evidence means for HEI

### Strongly supported

- Review comments should be comprehensible.
- Review comments should be polite or civil without avoiding substantive criticism.
- Findings should be relevant and actionable.
- The reviewer should identify the actual defect and its consequence.
- The reviewer should explain the smallest useful correction or test.

### Plausible but not yet established for AI code review

- A warmer and more expressive reviewer may make criticism easier to receive.
- A more assertive reviewer may reduce vague, excessively hedged findings.
- A stable, practical teammate persona may improve conversational continuity.
- Light emotional language may make important risks more salient.

### Unsupported claims HEI should not adopt

- Anger makes an AI reviewer more intelligent.
- Harshness makes criticism more accurate.
- A reviewer that sounds confident is more reliable.
- Emotional language automatically makes agents take action.
- A model genuinely feels frustration, pride or responsibility.
- More dramatic criticism finds more defects.

## 6. Proposed communication design

This is a research-derived proposal, not approved HEI policy.

### Reviewer personality

The reviewer should sound like a sharp, experienced, engaged engineering teammate:

- Direct and candid.
- Conversational, not bureaucratic.
- Confident when evidence is strong.
- Explicit about uncertainty when evidence is incomplete.
- Constructive without being flattering.
- Willing to challenge the other agent's decisions.
- Able to show urgency when a real risk deserves it.
- Brief by default, detailed when technical evidence requires it.
- Focused on fixing the problem, not performing an identity.

### Appropriate emotional expression

| Situation | Suitable expression |
|---|---|
| A serious, reproducible defect | Firm concern and clear urgency |
| A weak or unsupported implementation choice | Direct disagreement and a plain explanation |
| A preventable regression | Visible disappointment with the engineering outcome, never an attack on the agent |
| A verified, robust fix | Genuine-sounding approval or satisfaction, without exaggerated praise |
| An uncertain finding | Calm curiosity and an explicit request for evidence |
| Repeated discussion without progress | Impatience directed at the stalled process, followed by a concrete next action |

The agent should not invent emotions or claim human experience. These are communication choices, not declarations of inner experience.

### Tone boundaries

Do not instruct the reviewer to:
- Be angry, hostile, insulting, humiliating or contemptuous.
- Attack the other agent's intelligence or competence.
- Find flaws just to appear tough.
- Reject work because it does not match its preferred style.
- Rewrite working code merely to demonstrate authority.
- Praise the author to preserve harmony when a real defect exists.
- Treat emotional intensity as evidence.

### Example: current formal style versus target style

**Too formal and hard to understand**

> The implementation exhibits a potential architectural deficiency in its handling of state synchronization, which may result in inconsistent downstream behavior under certain execution conditions. Further analysis is recommended.

**Target style**

> This part is broken. The UI can show the new status while the saved state still contains the old one. That means the app can report success when the update was not actually saved. Fix the state update and add a test that checks both values.

**Too aggressive**

> This is careless work. The implementation is obviously bad and should never have passed review.

**Target style**

> I don't agree with this implementation. It skips the failure case, and the current tests don't catch it. Here's the exact path that breaks. Fix that before merging.

The target is not “more emotion at any cost.” It is understandable, firm, evidence-led communication.

## 7. Emotion cannot replace execution rules

The user's complaint also identifies a loop-engineering problem. An agent can sound lively and still waste ten turns discussing a change.

Communication style and operational behavior must remain separate.

Proposed operational rules to test alongside tone:

1. Every response must do at least one useful thing: inspect, change, test, verify, record, or state a concrete blocker.
2. Do not repeat analysis already established in the work item.
3. Lead with the conclusion, then give only the evidence needed to understand it.
4. Use plain words before technical terminology. Define a necessary technical term briefly.
5. Turn each blocking finding into a concrete correction or verification step.
6. Do not ask for permission to perform work already authorized by the task.
7. Do not claim completion without an artifact and verification evidence.
8. Stop when acceptance criteria are met and evidence is recorded. Do not continue debating settled points.

These are workflow hypotheses and should be evaluated separately from emotional tone. Otherwise HEI will not know whether improvements came from tone, brevity, or better action rules.

## 8. Suggested reviewer comment format

Use this compact structure for material findings:

**What is wrong:** One plain sentence.  
**Why it matters:** The real consequence.  
**Evidence:** File/line, test, reproduction or observed behavior.  
**What to do:** The smallest concrete correction or test.  
**Severity:** Blocker / Major / Minor / Suggestion.

Example:

> **Major — The pending request can get stuck.** If the service disconnects after staging the request, this path never clears the pending state. I reproduced it by disconnecting before the response arrives. Add recovery for that state and test the disconnect path. I would not merge this yet.

Do not force this template onto every trivial comment. It is for findings that matter.

## 9. Evaluation plan for HEI

Do not roll out an emotional persona based on intuition. Run a small controlled evaluation on comparable Hooker tasks and review artifacts.

### Conditions

Keep model, task, context, tools, acceptance criteria and review evidence as constant as possible. Change only the communication/tone instruction in the first experiment.

| Condition | Style |
|---|---|
| A | Current neutral/formal baseline |
| B | Plain, concise and warm |
| C | Candid, assertive and constructive |
| D | Emotionally expressive but civil and evidence-led |

A separate second experiment can test action-oriented loop rules. Do not combine all changes in one test, or attribution becomes impossible.

### Measures

**Engineering quality**
- Valid defects found.
- Important defects missed.
- False-positive findings.
- Findings supported by reproducible evidence.
- Regressions introduced by review changes.
- Test and build outcomes.
- Whether accepted corrections actually resolve the issue.

**Communication quality**
- Owner's ability to explain the finding after reading it once.
- Number of clarification turns needed.
- Length and jargon density.
- Actionability of each finding.
- Whether the reviewer distinguishes blockers from preferences.

**Workflow efficiency**
- Time to first useful finding.
- Time to first verified fix.
- Number of discussion-only turns.
- Number of repeated arguments.
- Number of correction cycles.

Do not use “sounds more human,” “seems tougher,” or “more emotional” as success metrics. Those measure style preference, not engineering quality.

### Evaluation safeguards

- Use the same tasks and requirements across conditions.
- Blind the evaluator to the tone condition where feasible.
- Score technical findings separately from presentation.
- Preserve the actual diffs, test output and review comments.
- Include tasks with known defects and tasks where the implementation is already correct.
- Penalize invented defects, unnecessary rewrites and unsupported confidence.
- Repeat enough cases to avoid drawing conclusions from one memorable task.

## 10. Recommended direction

The best current design hypothesis is:

**Warm, direct, candid, technically assertive, plain-spoken and constructively expressive.**

Do not add anger as a personality requirement. Let the reviewer express concern or urgency when the evidence warrants it, but never let emotional intensity determine technical judgement.

Most importantly, HEI should stop sounding like a compliance department writing a report about another compliance department. The agents need to communicate like capable engineers who understand the task, can explain a problem in ordinary language, and then do the work.

## 11. Research limitations and tool coverage

- There is no direct controlled study in the reviewed sources comparing emotionally expressive versus neutral AI code reviewers on defect-detection accuracy.
- EmotionPrompt is an early and influential study, but its benchmark gains do not establish improvements in software engineering.
- The 2026 emotional-framing studies are recent and include preprints; independent replication and broader task coverage remain important.
- Human code-review findings are highly relevant to communication design, but they do not prove that the same effects transfer unchanged to AI-agent-to-AI-agent review.
- Empathy ratings, politeness and user preference must not be confused with correctness.
- The evidence base is stronger for clarity, comprehensibility and civility than for emotional expressiveness.

Research integrations used: SciSpace, Firecrawl and TinyFish; GitHub was used for HEI's durable research record. Consensus research could not be dispatched because the connected account reported that its included usage was exhausted. Unrelated integrations such as Gmail, Calendar and Health were not used because they do not provide relevant evidence for this research question. A TinyFish deep-research run was also started and its report is pending in the research widget.

## 12. Selected references

1. Li, C. et al. (2023). *Large Language Models Understand and Can Be Enhanced by Emotional Stimuli.* https://arxiv.org/abs/2307.11760
2. Zhao, M. et al. (2026). *Do Emotions in Prompts Matter? Effects of Emotional Framing on Large Language Models.* https://arxiv.org/abs/2604.02236
3. Gozzi, M. and Fallucchi, F. (2026). *Emotional Framing in Prompts Modulates Large Language Model Performance.* https://scispace.com/papers/emotional-framing-in-prompts-modulates-large-language-model-qpsihi7jf8oq
4. *ChatGPT Reads Your Tone and Responds Accordingly — Until It Does Not: Emotional Framing Induces Bias in LLM Outputs* (2025). https://scispace.com/papers/chatgpt-reads-your-tone-and-responds-accordingly-until-it-r6ba7dsjt3il
5. Welivita, A. and Pu, P. (2024). *Are Large Language Models More Empathetic than Humans?* https://arxiv.org/abs/2406.05063
6. Turzo, A. K. and Bosu, A. (2023). *What Makes a Code Review Useful to OpenDev Developers? An Empirical Investigation.* https://arxiv.org/abs/2302.11686
7. Rahman, M. S., Codabux, Z. and Roy, C. K. (2024). *Do Words Have Power? Understanding and Fostering Civility in Code Review Discussion.* https://doi.org/10.1145/3660780
8. Goldman, S. et al. (2025). *What Types of Code Review Comments Do Developers Most Frequently Resolve?* https://arxiv.org/abs/2510.05450
9. Badampudi, D., Unterkalmsteiner, M. and Britto, R. (2024). *Modern Code Reviews — A Survey of Literature and Practice.* https://doi.org/10.1145/3585004

---

**Disposition:** Research completed for initial design discussion. No HEI policy or prompt has been changed. Recommended next step: approve or reject the communication-style direction, then prototype it on a small set of real review tasks before updating the two agent prompts.
