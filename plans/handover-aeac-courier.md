# Hand-over: Edge AI Core as a second Courier source (2026-12-13)

For a fresh build session. Everything you need is in Jira and in the two repos. This file tells you the order, the rules,
and the points where you stop and hand Archit his step lists through the design session. The architecture is approved;
do not reopen it. If something in the code contradicts a story, stop and ask the design session.

## Read first

1. Epic **COUR-24** (Courier side) and epic **AEAC-68** (Edge side) at `https://archit342000.atlassian.net/browse/<KEY>`.
   Their Descriptions hold the approved design, the findings with file references, the decisions and what is unverified.
2. The approved architecture text: `/home/archit-anand/.config/Claude/side-session-notes/local_20c78292-43f8-4ff5-b99d-d4b2ad6a8381/aeac-courier-architecture.md`.
3. In each repo, `AGENTS.md` and `CLAUDE.md`, and the `ticket` skill (`.claude/skills/ticket/SKILL.md`). Each story is its own
   plan: Description, Acceptance Criteria, tests, and "Waits for". Run the `plan` skill on a story only if the design session asks.

## Repos and projects

| Side | Repo | Jira | Default branch for work |
|---|---|---|---|
| Courier | `/home/archit-anand/Coding/repos/courier` | COUR | `develop` (git-flow, PRs to `develop`) |
| Edge AI Core | `/home/archit-anand/Coding/repos/android_edge_ai_core` | AEAC | `develop` (git-flow, PRs to `develop`) |
| Design | `/home/archit-anand/Coding/repos/console-at-rest` | none | through the `design` skill only |

Never switch or edit the main checkout of `android_edge_ai_core`; it holds uncommitted work. Use worktrees under
`/home/archit-anand/Coding/repos/android_edge_ai_core-worktrees/`. Do the same for Courier (its main checkout has untracked
plan files). AEAC-60 (video embeddings) is in progress in Edge: rebase over it if it lands first.

## Stories and order

Jira Blocks links mirror these inside each project. Across projects they are "Waits for" lines and Log lines.

| Wave | Courier (COUR) | Edge (AEAC) | Waits on Archit? |
|---|---|---|---|
| 1 | COUR-25 relay spec, roster `client_id`, Python reference, vectors | AEAC-69 unexport service (release only), record the outbound exception; AEAC-70 design the Courier screens (`design` skill) | no |
| 2 | COUR-26 Worker relay; COUR-27 admin `source pair-phone` / `source remove`; COUR-28 Kotlin source core | (AEAC-70 may continue) | **COUR-26: step list A before merge** |
| 3 | COUR-29 Kotlin relay link | | no |
| 4 | COUR-30 end-to-end stack | AEAC-71 Courier link in `InferenceService` (after AEAC-69 **and COUR-29 merged**) | no |
| 5 | COUR-31 docs and `docs/runbook-phone.md` | AEAC-72 build the Courier screens (after AEAC-70, AEAC-71) | no |
| 6 | | AEAC-73 go-live, Doze trial, release (after AEAC-72 **and COUR-31 merged**) | **step list B, then step list C** |

Parallel work: COUR-26, COUR-27 and COUR-28 touch different folders (`worker/`, `python/src/courier/admin/`,
`kotlin/`) and can run at once. COUR-25 and COUR-27 both touch `python/src/courier/`; land COUR-25 first.

## Archit's step lists (only at these points, through the design session)

You never ask Archit directly. Send the step list as text to the design session (`SendMessage` to
`local_20c78292-43f8-4ff5-b99d-d4b2ad6a8381`), with its purpose in one line, and wait for its reply with the results.

- **A: when COUR-26's PR is ready, before it merges.** Peer runbook check 1 (does Access send the JWT on a WebSocket
  upgrade). The exact text is in COUR-26 under "Archit's step list A". If 1b is not `101`, do not merge; report it.
- **B: when AEAC-72 is merged and COUR-31 is on Courier's `develop`.** The go-live: Courier `docs/runbook-phone.md` steps 1
  to 7 (deploy, Access hostname, Custom Domain, `source pair-phone`, switch on, first request, record). Send the merged
  runbook's text, not the draft in COUR-31. Name the debug APK (version and commit) that he installs.
- **C: right after B passed.** The one-night Doze trial. The exact text is in AEAC-73 under "Archit's step list C". After it,
  record the decision in AEAC-68 as AEAC-73 says.

Nothing else needs Archit: no secret, dashboard step or phone step is needed before step list A.

## Rules (from the brief, the repos and the design session)

- **Secrets:** never read `secrets/`, `data/`, `.env` files, `~/.config/courier`, `~/.gradle/gradle.properties` or any key file;
  never print a secret. Do not touch any running container, the tunnel, Cloudflare or the live Courier stack. Never run
  `wrangler login`, `wrangler deploy` or `wrangler tail`; deploys are Archit's (step list B).
- **Keys made on the laptop (COUR-27):** shown once as a QR on the terminal's alternate screen, scrollback cleared on every
  exit, never written to a file or a log (byte-scan tests), buffers zeroed after display, and the Python copy limit documented.
- **Edge outbound exception (AEAC-69):** Archit's words and scope exactly: opt-in, off by default, set only in the app (never
  an intent extra), outbound only to his own gateway, sealed. No other outbound call.
- **Edge token:** read from `TokenManager` per request; never copied or stored elsewhere.
- **Screens:** nothing is built before AEAC-70's drawings land in console-at-rest. The build is compared against the
  drawings (side-by-side screenshots in Verification).
- **Decisions made, do not reopen:** Google code scanner (no camera permission; Play services dependency documented);
  InferenceService unexported in release (debug-only export keeps `scripts/device.sh`); roster pushed down the socket; no
  `specialUse` until targetSdk 35; one Durable Object (no second object); trials A and B dropped.
- **Process:** each story goes through the repo skills: `implement`, then `verify`, then `review`, then `resolve-review`, then
  `ship`. Ticket mode means Jira is the record: plan, notes, verification and review go into the issue. Write to Jira one
  call at a time. No GitHub Actions. No attribution lines or model names in commits or PRs. Plain words, results first.
  Never merge without the repo's usual review rules. Nothing goes to `main` outside a release.
- **Checks:** Courier `./check` (and `./check --e2e` from COUR-30 on); Edge `./gradlew testDebugUnitTest lintDebug` and
  `scripts/check_docs.sh`. Edge builds need `-PconsoleAtRest.dir=...` (and, from AEAC-71, `-Pcourier.dir=...`) in a worktree,
  as `docs/standards/dependencies.md` says.

## What is still unverified, and where it gets settled

| Claim | Settled by |
|---|---|
| Access sends `Cf-Access-Jwt-Assertion` on a WebSocket upgrade | step list A (COUR-26) |
| One Access application can hold both hostnames | step list B, step 2 (else a second AUD needs a Worker change) |
| The socket survives Doze with the battery exemption, and the edge's idle timeout | step list C (AEAC-73) |
| A client disconnect reaches the Durable Object (CANCEL) | COUR-30 under `wrangler dev`, then step list C step 6 |
| Worker CPU and Durable Object counts per relayed request | COUR-30 counts, then the design session's dashboard read after C |

## When you finish

Close each story through the `ticket` skill when its PR is merged and verified. When all children of an epic are Done and
its acceptance criteria are ticked from verification results, suggest closing the epic to the design session. Do not close it yourself.
