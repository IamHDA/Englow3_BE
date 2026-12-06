# Latency improvement plan — 20 October 2026

## Baseline and scope

The supplied testing log records 253.382 seconds of Spring startup and 264.993
seconds of process uptime at startup completion. Flyway validates in 1.574 seconds
and performs no migration. Requests after startup sometimes take 3–9 seconds;
neither a health response nor a successful deployment proves ordinary API latency.

Changes cover BE packaging/startup diagnostics, the account bootstrap read path,
and browser recovery. Keep authorization, schema validation, Flyway, admission
limits, and truthful readiness. Do not purchase hosting, copy testing data, add
keep-alive automation, or consume learner AI quota for performance tests.

## Execution order

1. Record controlled baseline: startup-to-readiness and representative authenticated
   reads on the isolated local PostgreSQL. Use the same CPU/heap, data and flags
   for comparisons. Separately retain the supplied Render log as a hosting baseline.
2. Extract the Spring executable archive at image build time. Benchmark the normal
   JVM against startup-oriented compilation before choosing a release default.
   Do not move uninitialized repositories behind a prematurely healthy endpoint.
3. Buffer startup steps and expose startup/Hikari/HTTP diagnostics to ADMIN only.
   These diagnose bean initialization, connection acquisition and request latency
   without logging prompts, tokens, SQL parameters or personal profile contents.
4. Combine account and onboarding reads in one owner-scoped bootstrap endpoint.
   Update BFF with older-backend fallback and preserve nullable onboarding behavior.
   Verify identical profile/onboarding values and no cross-account caching.
5. Keep the browser's bounded recovery active long enough for the measured cold
   start, with capped backoff, hidden-tab/offline handling and one recovery event.
   This improves recovery, not the server's actual startup duration.
6. Run focused and full checks, production builds, and a controlled before/after
   comparison. If promoted to testing, verify release SHA and first-use latency
   separately; report local measurements as local, never as a Render SLA.

## Acceptance and rollback

- A smaller startup time counts only if readiness and first authenticated reads
  remain correct. Preserve Flyway/schema validation and worker scope isolation.
- Bootstrap must reduce CurrentUser's two sequential REST calls to one on the new
  BE, and retain compatibility with a backend that lacks the endpoint.
- Guest, learner and staff cannot access startup/metrics diagnostics. Admin can.
- Startup-oriented JVM options must be reversible through deployment configuration;
  reject a material steady-state regression in the controlled comparison.
- Browser recovery must still work after two minutes and stop at its documented
  bound; it must not replay mutations or issue paid AI requests.
- Render Free may still sleep on idle. Eliminating that hosting delay requires a
  separate, user-approved infrastructure choice; do not promise it away in code.

References: [Spring Boot efficient packaging](https://docs.spring.io/spring-boot/3.5/reference/packaging/efficient.html),
[startup instrumentation](https://docs.spring.io/spring-boot/3.5/reference/features/spring-application.html),
[Render idle behavior](https://render.com/docs/free#spinning-down-on-idle).

## Local results

Three runs per variant, one pinned CPU, ActiveProcessorCount=1, 256MB heap,
isolated local PostgreSQL, AI disabled:

- Original executable jar: median readiness 29,875ms, CPU 28.38s.
- Extracted original jar: median readiness 27,109ms, CPU 25.94s.
- Extracted original jar with tier-1 compilation: median readiness 11,843ms.
- Final jar with bootstrap/diagnostics and tier-1 compilation: median readiness
  12,407ms, CPU 11.77s — about 58% lower than the original controlled baseline.

These are local constrained-process measurements, not a prediction of Render's
wake time. The compilation option is enabled by CD for testing only; other
branches retain their normal JVM compilation mode. Render can override it through
`JAVA_TOOL_OPTIONS`; removing `-XX:TieredStopAtLevel=1` restores normal tiering.
Extraction does not require a database or learner content during image build.

The database regression test verifies snapshot parity, no profile insertion on
GET, account isolation, at most three SQL statements for a learner bootstrap and
one for a Staff/Admin bootstrap. The old two-call read takes more statements.
No global profile cache or larger connection pool is introduced.

The same original jar was also exercised with 100 measured authenticated local
profile reads per JVM mode after 20 warmup requests: normal tiering median/p95
16/47ms; tier-1 median/p95 15/16ms. This small CPU-constrained read test found no
regression for that endpoint; it does not establish throughput for all workloads.

Before changing testing, a small three-sample warm read measured median CurrentUser
GraphQL latency of 1,797ms and the equivalent sequential REST pair at 844ms.
Retain sample count, release SHA and timing artifacts when comparing after deploy;
network/capacity variation remains relevant. No AI inference is used by this test.

## Release checks

- Backend clean verify: 729 tests, no failures or errors; three opt-in pipeline
  batch tests skipped. No schema migration is added by this change.
- BFF: 199 tests, type check, lint, production build, and stable GraphQL codegen.
- Web: 315 tests, production build, lint, and repository formatting check. A final
  focused recovery run also passes with the released 10-second backoff cap.
- Local browser/API acceptance: 27 checks pass across Learner, Staff and Admin,
  including one bootstrap backend call, account parity, diagnostics authorization,
  empty assessment filters, mobile overflow, and absence of browser page errors.
- Testing promotion must verify the deployed SHA and repeat warm account timings.
  A public numeric startup timing enables a direct Render comparison without
  exposing detailed bean or pool diagnostics.

## Testing measurements and AI dispatch follow-up

The first testing release (`1651e2ac` BE, `56d3930` FE/BFF) passed both deployment
pipelines and all 27 role/browser checks. Render reports 116.998s to application
readiness, compared with the supplied 253.382s log. This is one deployment
comparison and excludes the platform's container wake-up time. Three measured warm
CurrentUser reads have a median of 1,172ms, versus the earlier 1,797ms sample;
the combined bootstrap REST read has a median of 406ms. Small samples are not SLAs.

The follow-up removes avoidable AI delivery waits without changing providers,
models, teacher approval, or inference budgets:

- Publish an internal wake signal after a new queue row is flushed. Handle it
  after commit, asynchronously on the existing two-thread worker executor; rollback
  and duplicate delivery must not trigger another notification.
- Coalesce signals, retain separate Tutor/grading lanes and durable polling, and
  check for the next job after a worker slot is freed. Scheduled polling remains
  the recovery path for restarts, other instances and provider backoff.
- Issue one bounded AI liveness wake-up in the background when BE is ready.
  Share concurrent liveness probes, cache success for five seconds and failure for
  one second. Do not invoke inference, change AI readiness, or add a keep-alive loop.
- During the first 30 seconds of a healthy Tutor reply, check every 1.5 seconds.
  Back off failures and longer work; preserve hidden/offline handling, the overall
  deadline, account isolation and cancellation.
- Verify transaction commit/rollback, worker concurrency/shutdown, probe caching,
  and an eight-second simulated reply appearing by 9.5 seconds. These tests do not
  measure or claim a reduction in the external provider's generation time.

## Role-flow release validation — 2026-11-11

`ProductionJourneysIntegrationTest` exercised the real Spring HTTP/security stack
through MockMvc and PostgreSQL 17. The measured learner had 5,000 scored quiz attempts (dictation attempts since quizzes were
removed in V126);
the same test adds 5,000 accounts before measuring the administrator list. Each route
has five warm-up requests and 40 measured sequential requests. The release verification
recorded these p95 values:

- `/api/user/me/bootstrap`: 10.71 ms (p50 8.75 ms).
- `/api/daily-path`: 14.01 ms (p50 11.10 ms).
- `/api/exams?size=12`: 14.36 ms (p50 11.51 ms).
- `/api/admin/users?size=20`: 22.75 ms (p50 19.02 ms).

These are local warm measurements, not a before/after comparison or a production SLO.
They exclude JWT signature verification, WAN latency, Next/BFF hops, cold starts,
concurrent peak load, storage transfers and AI inference. Repeat the staging checks
in `production-ops-runbook.md` before promoting a release.

This change keeps learner authorization free of a role query. Back-office HTTP calls
pay one indexed role lookup to reject revoked JWT privileges. Author lists filter
before pagination and use owner/status indexes. Submission/task/history reads no
longer acquire write locks; assignment and grading retain row locks and version checks.
TOEIC reference tables are validated and appended with one bulk SQL insert. Roadmap
polling pauses while the document is hidden, and generation failures retain a visible
recovery path without blocking self-directed practice.


## Render incident follow-up — 2026-12-01

The supplied log records successful startup in 165.413 seconds (169.056 seconds
of process uptime). Flyway validation takes 1.077 seconds and applies no migration.
At 01:23:09 UTC (08:23:09 Vietnam time), Spring receives a graceful shutdown;
the next process starts at 01:29:28 UTC. The application log alone does not identify
whether Render stopped it for idleness, a deploy, a health failure, or another
platform action. Check the corresponding Render Events before assigning a cause.
There is no out-of-memory exception or migration failure in the supplied excerpt.

Public testing probes during this investigation returned HTTP 200 for liveness,
readiness, plans, BFF status and the web status proxy. `/actuator/info` identifies
release `2363570dc54bcd5b73f8e6db23130767c3e32890` with 184.897 seconds to readiness.
A single warm `/api/plans` sample (an endpoint since removed with paid plans, V122) takes 0.394 seconds; the web status proxy sample
takes 1.251 seconds. These samples establish current reachability, not authenticated
journey health or sustained latency, and are not measurements of the local patch.

The web forwarding fix removes session refresh from public `/system` probes and
starts one deadline before refreshing an authenticated session. Waiting for that
refresh is abortable, and an expired request never forwards a delayed write when
Auth eventually returns. Existing query recovery remains bounded; writes are not
replayed. Tests exercise an indefinitely pending session, a late session result,
public probes, browser cancellation and cold-start recovery beyond two minutes.
No hosting settings, shared database or deployment were changed by this fix.

For deployment, retain `/actuator/health/readiness` as the Render HTTP health check
and inspect Events/CPU/memory alongside failed requests. Free-instance sleep is a
hosting limitation; removing it requires an always-on service. See the
[Render free-instance documentation](https://render.com/docs/free) and
[health-check requirements](https://render.com/docs/health-checks).

## Whole-web loading implementation — 2026-12-01

The dictation catalogue now exposes `/api/dictation/catalogue`: twelve summaries
per browser page, with server-side topic/title/CEFR/progress filtering, allowlisted
ordering, owner-scoped completion counts, total count and an independent latest
practised lesson. A single read-only CTE query returns metadata rather than loading
sentences/transcripts or signing every audio URL. The existing mobile list route
is retained. PostgreSQL integration tests cover filtering before pagination,
empty/out-of-range pages, deterministic ordering, unpublished lessons and owner
isolation. No schema migration was added for this performance read model.

Daily-path lifetime and today's activity counters now share one query, scanning
each source activity table once instead of separately deriving both sets of
counts. A parity test includes historical/today's activity and another learner.
Existing transaction boundaries, owner filters and connection pool limits remain.

Local Java `formatter:validate clean verify` completed with 2,012 tests, zero
failures/errors and three skips on the dedicated PostgreSQL 17 cluster. A separate
production-JAR HTTP smoke used ephemeral ES256 keys and synthetic local accounts
through the real BFF, JWT verification, BE and database: all three signed-in
identities matched their owner; Guest private access returned 401; admin users
returned 403 for Learner/Staff and 200 for Admin. The three warm combined learner
daily-path/catalogue GraphQL samples took 24.57, 19.98 and 18.30 ms. The fixture
is small and local; these are neither production p95 nor before/after estimates.
The temporary accounts were removed and signing keys were kept only in memory.

Frontend follow-up bounds Auth waiting, deduplicates claims within one request,
pauses read polling when hidden/offline, adds sampled anonymous web-vital logs
and CI route bundle budgets, and renders the cookie notice in initial HTML. The
mobile-simulation login LCP changed from a 5,420 ms sample to a 1,976 ms sample.
Subsequent measurements are recorded separately. They do not measure Render,
real-user p75, INP, all authenticated browser flows or concurrent production load.

Deploy BE before BFF before web, verify both release SHAs and repeat representative
warm and cold journeys on staging. The new web catalogue requires the new BFF/BE
contract. Keep earlier uncommitted feature migrations out of shared databases
until their exact release is published. No deployment or hosting purchase was
performed as part of this local implementation. Frontend operations and rollback
instructions are in `Englow3_FE/apps/web/docs/loading-performance.md`.
