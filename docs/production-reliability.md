# Production reliability review

## Delivery scope

Changes are local. The individual-account architecture and migration files remain intact. Production logs from December 28?29 show schema 23, successful validation of all 23 migrations and no pending migration. The existing untracked business removal report is outside this change.

### Android launch

The public version GET and Play check run concurrently. Each has a five-second deadline. A timeout, missing or invalid build number, malformed response or transport failure keeps the policy pending. A known mandatory Play update takes precedence. A supported build requires a valid positive integer minimum and a valid installed build. The backend sends Cache-Control no-store and the client requests revalidation.

Pending blocks onboarding, account restoration and protected navigation. The shared API client also blocks requests including unauthenticated mutations, except the bodyless public policy GET. The update screen uses the immediate Play flow when available and the store listing as fallback. Restart after installation to check the new build. iOS retains its existing behavior.

Concurrent checks share the same promise. Timed-out requests are aborted and their eventual results are ignored. Only pending policy reads retry after delays of 2, 5 and 10 seconds. A network or foreground event can advance a scheduled check. One further recovery event is allowed after exhaustion. Manual retry starts a new bounded check. No mutation is replayed. The Android connectivity listener is scoped to pending startup.

This is a client-side launch policy. A previously released app or direct API client can still call the server. A minimum raised during an already active session takes effect at the next launch. The new native event requires a compatible binary. Validate airplane mode, an interrupted Play update and a cold backend on a real Android device before a release.

## CI and deployment isolation

Railway reports master for both services, the repository root for the backend and /ai-service for AI. Both have checkSuites disabled. Verify effective Dockerfile selection in the build logs before applying watch paths. Railway resolves paths from the repository root even with a service root directory.

| Service | Proposed watch paths, one per line |
| --- | --- |
| Backend | /Dockerfile, /.dockerignore, /.gitattributes, /.mvn/**, /mvnw, /pom.xml, /src/**, /docker-entrypoint.sh |
| AI | /ai-service/Dockerfile, /ai-service/.dockerignore, /ai-service/requirements-runtime.txt, /ai-service/app/**, /ai-service/knowledge/**, /ai-service/scripts/**, /ai-service/main.py, /.gitattributes |

The backend build copies the Maven wrapper, descriptor, source tree and entrypoint. AI installs the runtime requirements, bakes the embedding model and copies its application, knowledge, scripts and main module. The Dockerfiles do not copy each other's folders, mobile code or the root contracts. Both test suites read the Gemini contract fixture. The backend migration test also reads the preflight SQL. These inputs trigger CI without forcing a rebuild. Tests under src are included by the backend Dockerfile. The AI Dockerfile excludes tests and development dependencies.

Production checks runs on master pushes and PRs targeting master, without event-level path filters. It classifies the complete Git diff, including both sides of renames. Missing bases select both suites. Backend runs the disposable PostgreSQL persistence suite and JVM startup smoke. AI runs the CPU regression suite. The final Production gate fails for a missing, failed, cancelled or skipped selected suite. Mobile-only changes skip those service jobs. Existing mobile CI and its native compatibility and OTA checks are independent.

GitHub returned no classic branch protection or active ruleset rules for master. After hosted validation, require the actual Production gate context on master. Avoid requiring workflows that are absent on unrelated changes. Existing filtered security, reminder and mobile workflows need their own always-reported gates before making them unconditional requirements.

1. Validate the first hosted runs for backend-only, AI-only, mobile-only and mixed changes. Check the full PostgreSQL suite, V23 smoke, CI duration and gate outcomes. Use a disposable branch or staging environment to exercise failure and cancellation.
2. Verify the proposed watch paths with staging deployments. Confirm that mobile-only changes create no backend or AI deployment. Confirm that root build inputs and AI knowledge changes trigger their respective builds.
3. Enable Wait for CI separately per service only after these checks. Railway evaluates all GitHub Actions suites for the SHA. A mixed commit can wait for mobile checks, including staging OTA work. One failed suite skips deployment. A cancellation can be ignored when another workflow succeeds. Runs taking more than two hours may cause a skipped deploy. Investigate skipped deployments before retrying the verified SHA.

## Startup and readiness

| Measurement | Production evidence |
| --- | --- |
| Backend process to Spring started | 20.461, 20.504, 24.503, 25.246, 30.909 seconds |
| Spring reported startup | 19.211?29.456 seconds |
| Repository scanning | 169?432 ms |
| Hikari start to pool ready | 1.2?1.9 seconds in four distinguishable samples |
| Flyway validation | 87?224 ms for 23 migrations |
| Hibernate core log to JPA factory ready | 1.2?8.1 seconds |
| JPA ready to Tomcat started | 6.3?10.2 seconds |
| AI container start to Uvicorn startup complete | 1.468 seconds in one sample, before lazy model loading |

Railway log timestamps can batch adjacent messages. The intervals overlap and cannot be added. Hibernate initialization and the post-JPA interval deserve further profiling. Bean creation, query parsing, security setup and external integrations cannot be individually attributed from these logs. No performance change was justified. CI now records the database, ORM and server milestones, startup readiness time and memory. For a finer breakdown, collect a short JFR recording on a disposable environment using the same image, heap, DB latency and already migrated schema. Compare cold and warm starts with the same integration configuration and inspect blocking calls and allocation before tuning.

| Service | Existing liveness | Proposed Railway path | Initial timeout |
| --- | --- | --- | --- |
| Backend | /api/v1/health | /api/v1/health/ready | 120 seconds |
| AI | /health | /ready | 180 seconds, provisional |

The backend requires Spring accepting traffic and a live database query. The new public AI readiness probe checks service-key configuration, enabled vision configuration, local-only model mode, pgvector, active knowledge, 384-dimensional storage and model loading. It returns a generic status and keeps detailed endpoints authenticated. It makes no paid provider request. Confirm local model availability, populated knowledge and memory headroom in staging before enabling it. The AI budget includes unmeasured first-load time. Measure several fresh boots before narrowing it.

Railway checks serverless services during deployment only. Its continuous health checks on other services can restart an unresponsive replica. Verify the implications of a shared database outage before activating AI readiness. No application keep-alive was added.

[Watch paths](https://docs.railway.com/builds/build-configuration#configure-watch-paths) ? [Wait for CI](https://docs.railway.com/deployments/github-autodeploys#wait-for-ci) ? [Health checks](https://docs.railway.com/deployments/healthchecks) ? [Database protection plan](railway-database-protection.md)


## Verification and remaining work

| Check | Result |
| --- | --- |
| Maven offline tests on Java 21 | 372 discovered, 273 passed, 99 skipped, zero failures. The PostgreSQL-dependent tests require disposable test databases. |
| AI unittest on Python 3.13 | 61 discovered, 60 passed, one skipped because native image fixtures were absent. |
| Mobile | 147 Jest tests across 23 suites, TypeScript and lint passed. |
| Mobile CI scripts | 61 passed after rerunning with local child-process and loopback access. |
| Android native module | Debug Kotlin compilation passed in an isolated development project. The Expo prebuild stalled after generating the project and was stopped. Full app packaging and device testing remain open. |
| CI | Parsed all eight workflows and syntax-checked the changed Bash steps. Exercised 16 classifier cases with simulated Git diffs and rejected failed, skipped and cancelled selected checks. |
| Deployment | Local controller and ASGI tests verified readiness. Production logs supplied startup measurements. No production requests, migrations, deployment or backup changes were made. |

The Docker engine and disposable PostgreSQL runtime were unavailable locally. The hosted Actions runs, actual Railway builder inputs, cold-start readiness with the local embedding model, live network recovery and a database restore drill are still outstanding.

## Proposed commits

1. Backend version policy cache control and database-aware readiness with controller tests.
2. AI deployment readiness, bounded database probes and service security tests.
3. Mobile launch policy, shared API guard, Android connectivity event and regression tests.
4. Master CI routing, reusable service suites and startup timing checks.
5. Reliability review and separate database protection plan.
