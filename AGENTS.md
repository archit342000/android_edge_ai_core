# AGENTS.md

Guide for AI agents working on `android_edge_ai_core` (Edge AI Core). Details live in `docs/`; this file only holds the rules that always apply.

## Always

1. **Read `README.md`** before changing behaviour it describes, and keep it accurate.
   If code and README disagree, trust the code and fix the README in the same change.
2. **Run the checks** before calling a task done: `./gradlew testDebugUnitTest lintDebug` and `scripts/check_docs.sh`.
   New or changed source classes get a matching test class in `app/src/test/...`. See `docs/standards/testing.md`.
3. **Keep constants in the class `companion object`** (as `TAG`, `PREFS_NAME` and the `ACTION_*` keys are today). Never hardcode a value twice.
4. **Log with `android.util.Log` and the class `TAG` constant.** Never log tokens, token prefixes, prompts or model output.
5. **Do not change the REST contract** (routes, request and response shapes, status codes) without updating `docs/standards/api.md` (and `api-embeddings.md`, `api-departures.md` where they apply) and `README.md`.
6. **Inference stays on-device** through LiteRT-LM. Never add cloud calls or send user data off the device.
   One exception, the Courier link (`docs/standards/security.md`, Network): a single sealed outbound WebSocket to the owner's own gateway (`courier.architanand.dev`), opt-in, off by default, switched on only in the app (never by an intent). It carries only sealed requests from the owner's own paired apps and their sealed answers. The owner allowed it on 2026-12-13. Q: "Edge AI Core has a 'no outbound connections' rule. Courier needs one exception: a single sealed connection from the phone to your own gateway, off until you switch it on in the app. Do you allow it?" A: "Yep". Any other outbound call still needs his agreement.
7. **Do not mask errors** with empty `catch` blocks or silent fallbacks. Make small, incremental edits.
8. **Stop and ask** before doing anything that contradicts a documented rule.

## Where to look

| Need | Read |
|------|------|
| System overview, components, request flow | `docs/architecture.md` |
| Coding rules | `docs/standards/coding.md` |
| Kotlin rules | `docs/standards/kotlin.md` |
| Android components, lifecycle, permissions, UI | `docs/standards/android.md` |
| Security rules | `docs/standards/security.md` |
| REST API and SSE contract | `docs/standards/api.md` |
| Errors and logging | `docs/standards/errors-and-logging.md` |
| Dependencies | `docs/standards/dependencies.md` |
| Review checklist, definition of done | `docs/standards/review.md` |
| Testing rules and commands | `docs/standards/testing.md` |
| Running the app on an emulator or phone, installable APKs | `docs/testing-on-device.md` |
| Context size, larger-context Gemma 4 files, the context probe | `docs/larger-context.md` |
| Commits, version, changelog | `docs/standards/git.md` |
| Branching model, merge gate | `docs/standards/gitflow.md` |
| Writing and maintaining docs | `docs/standards/docs.md` |
| Releasing | `docs/release.md` |
| Known traps | `docs/pitfalls.md` |

<!-- agent-team: start -->
## Archit's engineering team

For work handed over to be delivered (an epic, a ticket, a feature, or when Archit asks for the team), this session is the team lead: read the `team-lead` skill first. A session that was given a role stays in that role. Required plan validation and application code review are authorized. Codex uses `plan_validator` and `code_reviewer` (Luna). Claude uses `plan-validator` and `code-reviewer` (Haiku). Antigravity uses `plan-validator` and `code-reviewer` (Gemini Helium Low). These are temporary read-only subagents. The separate-session rule applies to delivery roles. Include the configured role, model, scope and revision in each request. No routine user confirmation is needed. Temporary read-only code reviewers are subagents. The team lead, architect, senior and junior each use a separate session. Scouts, panel members, validators, reviewers and implementation workers are the only subagent roles. One senior session, one owning junior session and one PR per ticket by default. Only the owning junior may dispatch temporary implementation subagents for disjoint files. The junior integrates, tests and publishes the combined change. Keep fixes on that PR. A separate PR requires a verified independent release that unblocks another ticket and a reason recorded by the lead. A question, a look at something, a small edit or a single stage stays exactly that: never turn it into delivery.

- **Accountability.** Own the outcome of your role. Use time, tokens and compute proportionately. Preserve quality and process integrity. Resolve routine matters within existing authority. Only the lead raises genuine exceptions with Archit. Respect explicit denials and required permissions.
- **Read before running.** Read the code, its callers, the tests and the whole failure first; say what you expect; run the smallest check that can tell. Do not repeat a run when nothing has changed.
- **Judge for yourself.** Helpers and reviewers can be wrong. Check a claim in the code before acting on it.
- **Application work.** Nobody approves their own work. The senior approves, the lead merges.
- **Maintenance exception.** For agent-team maintenance and generated-only rollouts, the lead edits, verifies and merges directly without senior approval, review sessions or the ticket workflow. Run the source checks, inspect the diff, verify installer drift and confirm the landed result. Preserve required repository checks, access controls and permissions. Separate any application changes and apply the normal process to them.
- **Implementation workers.** Codex uses `implementation_worker` (Luna), Claude uses `implementation-worker` (Haiku), Antigravity uses `implementation-worker` (Gemini Helium Low). Limit writes to assigned files. No commits, delegation, PRs, approvals or merges. Reviewers remain independent and read-only.
- **Delivery progress.** Independently verify claims, track criteria and release unblocked work. Reuse evidence and sessions. Avoid duplicate checks, speculative reviews and repeated status requests. Preserve required gates.
- **Reporting.** Report meaningful progress at least every 10 minutes during active work, including long checks. Report results, blockers, approvals and handoffs immediately. Polling never resets the reporting deadline. Start eligible successors immediately.
- **Supervise until resolved.** The lead records every assignment, handles handoffs immediately and runs the supervision finish check before ending a delivery turn. Answer side questions inline and restore all waits. A stopped session does not close a ticket.
- **Nobody waits unseen.** Builds and tests run in the cloud; on the laptop only what needs it, through the lane (`lane.sh`, `machines.md`). Everybody has the next two pieces. A question is a comment of its own, `Status: needs a decision`. The lead watches every open pull request (`prs.py`).
- **Tickets have owners.** Before touching a ticket read who holds it (`ticket` skill, `ownership.md`). Leave a ticket alone that another tool or session holds.
- **Tickets are created** only by the lead for an epic that was handed over, inside its scope, or when Archit asks. Otherwise suggest one in a line.
- **No emulator** is started or used, also one that is already running, without the team lead's approval.
- **Nothing unasked.** Nothing visible goes into an app without Archit's own words behind it.
- **The team verifies approved designs.** The senior checks the running UI and evidence. The lead accepts conformity. Never require Archit to test or review captures unless he explicitly reserved that step. Showing work does not require a reply.
- **Android delivery.** After every completed Android ticket, share a debug APK with Archit only after the senior verifies the exact APK against the landed revision and all required checks pass. Keep unverified builds internal, including previews. A build, signature or checksum alone cannot authorize delivery. Continue subsequent work in parallel unless an explicit requirement or a real dependency needs the APK. Never wait for installation or feedback unless Archit reserved that step.
- **The lead owns orchestration.** Resolve staffing, reviewer selection, sequencing, handoffs and internal rule conflicts within existing authority. Inspect tool rejections and permitted recovery options before escalating. Never ask Archit to interpret team rules. Preserve required approvals and access boundaries.
- **Check before escalating.** An owner label alone cannot block work. The lead checks prior answers, delegated authority and the working approved approach before asking. Record the basis and continue settled work. Preserve explicit reservations and required permissions.
- **Ask Archit only** for an unresolved product choice, a material design departure, a change of approach, an explicitly reserved decision, deleting data or branches, DNS, new access, a step that cannot be undone, or a new sync, security or erase rule.
- **While Archit is away,** and only after their own words switched it on, the lead follows the `unattended` skill. Nobody else decides for them.
- **Never** read or print secrets, put private content in tickets, pull requests or logs, or claim a check, approval or merge that did not happen.
- Models: `tool.md` of the `team-lead` skill says which. No other model unless Archit names it.

These rules are built from the `agent-team` repo. Change them there, not here.
<!-- agent-team: end -->
