---
title: Testing
parent: Development
grand_parent: Internal
nav_order: 3
---

# Testing

## Running the tests

```bash
./gradlew test
```

Runs the tests across all modules. CI runs the same command; it's a required check for merging to `main`.

## What is tested today

The suite is small — being honest about that is more useful than implying coverage. What exists:

| Module | Tests | Roughly what they cover |
| --- | --- | --- |
| `backend` | `CourseServiceTest`, `CodeServiceTest`, `LabServiceTest`, `ProblemServiceTest`, `CourseAccessServiceTest`, `LabHealthServiceTest`, `StudentIdentityServiceTest`, `ApiTokenStoreTest`, `CanvasSyncServiceTest` | Service-layer logic; `CourseAccessServiceTest` pins who counts as a member and that only the TA escapes the lab window; the Canvas one also reads a submission tree from a temp dir, refuses a problem name that is not in the lab, leaves the TA off the roster, and pins down how a course fragment resolves and what a miss lists |
| `backend` | `controller/HealthControllerTest`, `controller/CanvasSyncControllerTest`, `controller/LabAccessControllerTest` | The `/health` endpoint; the CLI-token-gated Canvas endpoints: who gets in, 404 bodies, and the JSON shape the CLI parses; and the student-app lab/autosave endpoints for a student versus the course's TA (every lab, no countdown, autosave outside the window) — all MockMvc slices |
| `backend` | `CliTokenAuthorizerTest`, `CourseAdminServiceTest`, `controller/CourseAdminControllerTest`, `controller/LabAdminControllerTest`, `controller/TaProblemControllerTest` | The admin API the CLI calls: what each CLI token role may do, the outcome (and HTTP status) of each operation, re-runs that change nothing, and changes sharing a course.yml running one at a time |
| `backend` | `GitServiceProblemPoolTest` | Problem uploads against a real git repo (with a stand-in formatter): one commit per upload, none for an identical re-upload, and a failed upload rolled back to the last commit |
| `cli` | `CliTest`, `MainArgsParsingTest` | Each command against a mocked server client: what it sends, what it prints, its exit code; global option parsing |
| `cli` | `CourseYamlSyncIntegrationTest` | The course.yml sync through real transactions (H2), behind the admin service the endpoints call |
| `cli` | `CanvasCliTest` | The Canvas commands, in one class: option wiring, assignment naming, dates and points, comment text, picking a Canvas course from a fragment, and the whole flow against a mocked server and a mocked Canvas |
| `cli` | `Cs30ApiClientTest`, `ApiSettingsTest` | The CLI's client for the server against a stand-in HTTP server (paths, bodies, uploads, timeouts); how the commands find their settings; and the command registry |
| `kt-judge` | `JudgeParserTest` | Parsing judge output into verdicts, including refusing a verdict when the run was cut short |
| `kt-judge` | `JudgeRunnerTest` | Counting a problem's graded testcases from its `data/` directory |
| `kt-judge` | `JudgeControllerTest` | The judge HTTP endpoints |
| `frontend` | `ContrastRatioTest` | Theme color-contrast logic (common test) |

`data` has no tests.

## How the tests are set up

- All JVM modules use JUnit 5 (`useJUnitPlatform()`).
- Backend and CLI tests use **MockK** and an **H2** in-memory database instead of PostgreSQL.
- `kt-judge` uses **springmockk** (`@MockkBean`); `HealthControllerTest`, `CanvasSyncControllerTest`, `LabAccessControllerTest` (MockK beans from a `@TestConfiguration`) and `JudgeControllerTest` use `@WebMvcTest` + MockMvc.
- Frontend tests are Kotlin Multiplatform common tests (`kotlin.test`), so they run without a browser or desktop window.
- `JudgeSelfTest` in the judge's main source is not a unit test — it backs the `/selftest` endpoint, which grades a known-good solution end to end to prove the judge can actually run a job.

## Where the gaps are

No test exercises the full run/submit path (client → backend → judge → git). The session lifecycle, `GitService` storage, and the OAuth flow aren't directly covered either. If you change any of those, verify by running the affected piece.
