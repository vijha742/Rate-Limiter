# TODO — Rate Limiter audit findings

Audit of the whole repo on 2026-11-29. Every item below was read in the code, and the
script/key behaviour was checked against the local Redis.

**What this repo does:** A Spring Boot service that rate limits HTTP requests per client IP.
It picks one of four algorithms (token bucket, fixed window, sliding window, leaky bucket),
runs it as a Redis Lua script, and returns `X-RateLimit-*` headers. Configs live in MongoDB.

**Load assumed:** the repo's own k6 suite — up to 100 concurrent users hitting one endpoint.
That is the number used to judge the performance items below.

**How to use this file:** work top to bottom. P0 items break the limiter or let it be
bypassed. P1 items are risky or slow. P2 items are polish and features. Each item has the
smallest fix that works — no new frameworks unless stated.

Related files: `ISSUES.md` (doc/code drift, mostly done), `Todos.md` (old wishlist, mostly
overlapping — this file supersedes it for code work).

---

## P0 — Must fix (limiter is broken, bypassable, or the app fails)

### 1. Every request hits MongoDB, and Mongo being down breaks every request
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:49-50`

- **Problem:** `evaluateRequest()` calls `configStore.getUserConfigWithIpAndEndpointAndUserTier(...)`
  on every single request, before it ever reaches Redis. Each request costs one Mongo round
  trip plus one Redis round trip. If Mongo is down or slow, every request fails — the
  limiter has no fallback for a config read.
- **Fix:** Cache the config lookup in memory. Load configs at startup and refresh them
  periodically (or on write), and wrap the lookup in a try/catch that falls back to the
  YAML fallback config on failure. `RateLimitManager.java:48` already has the TODO for this.
- **Verify:** Stop Mongo, send 10 requests, all must still return 200/429 (not 500).

### 2. The YAML endpoint and tier config is never used
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:28`, `src/main/resources/application.yaml:22-46`

- **Problem:** `application.yaml` defines limits per endpoint and per tier (`/api/test` free
  vs premium, `/api/test/v2`, `/api/config`). The manager injects `EndpointConfigService`
  and never calls it. The only two paths are Mongo (tier hardcoded to `"free"`) and the
  global fallback. So editing the YAML changes nothing at runtime.
- **Fix:** In `evaluateRequest()`, when Mongo has no match, look up the URI in
  `EndpointConfigService.getEndpointConfig(uri)` and use that endpoint's algorithm and
  parameters (tier from the request, see item 30). Keep the global fallback as the last step.
- **Verify:** Set `/api/test` free tier to `capacity: 1`, `refillRate: 0` in the YAML, restart,
  send 3 requests — the 2nd and 3rd must be 429.

### 3. `POST /api/config` stores a config that nothing reads
`src/main/java/com/vikas/rate_limiter/config/ConfigurationStoreService.java:28`, `src/main/java/com/vikas/rate_limiter/controllers/TestController.java:42-49`

- **Problem:** The v1 endpoint writes to an in-memory map. `RateLimitManager` never reads that
  map, so the call returns `true` and nothing changes. Every README example and every k6
  script uses this endpoint, so all of them configure nothing.
- **Fix:** Pick one store and use it. Either (a) make `RateLimitManager` read this map
  before Mongo, or (b) delete the in-memory store and make `/api/config` write to Mongo.
  Option (b) removes a class and keeps one source of truth.
- **Verify:** POST a config with `capacity: 1`, then send 3 requests — the 2nd must be 429.

### 4. Sliding window counts requests per millisecond, not per window (bypass)
`src/main/resources/scripts/sliding-window.lua:23`

- **Problem:** `ZADD KEYS[1] now now` uses the timestamp as the *member* value. Two requests in
  the same millisecond write the same member, so the set only grows by one. With
  `maxRequests=2`, five requests inside one millisecond were all allowed (checked against
  Redis: `ZCARD` stayed at 1). The effective limit becomes "N requests per millisecond",
  i.e. no limit at all.
- **Fix:** Use a unique member per request, e.g. `redis.call("ZADD", KEYS[1], now, now .. "-" .. redis.call("INCR", KEYS[1] .. ":seq"))`.
  Cheaper: pass a unique id from Java (`now` + a counter/random suffix) as `ARGV[5]` and use it
  as the member.
- **Verify:** Run the script 5 times with the same `now` and `maxRequests=2`; only 2 calls may
  return allowed=1 (today all 5 do).

### 5. The Redis key has no algorithm in it, so switching algorithms breaks the client
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:90-99`

- **Problem:** The key is `prefix:ip:uri` for all four algorithms. Token bucket and leaky
  bucket store a hash, fixed window stores a string, sliding window stores a sorted set.
  Change the algorithm for the same IP and URI and Redis replies
  `WRONGTYPE Operation against a key holding the wrong kind of value` (reproduced locally).
  The exception escapes the filter, so that IP gets 500 on every request until the key expires.
- **Fix:** Put the algorithm in the key: `prefix:algorithm:ip:uri`. One line in `buildKey()`.
- **Verify:** Configure TOKEN_BUCKET for an IP, then switch it to FIXED_WINDOW, and confirm
  requests keep working.

### 6. Missing or wrong parameters crash the request with a 500
`src/main/java/com/vikas/rate_limiter/algorithm/*.java`, `src/main/java/com/vikas/rate_limiter/RateLimitManager.java:63,66`

- **Problem:** The algorithms read parameters with `parameters.get("capacity")` etc. and
  unbox them. A missing key gives a `NullPointerException`. The names are also inconsistent
  between places: the code wants `flowRate` and `windowTime`, but the project's own fixtures
  and docs use `leakRate` and `windowSize` (`RateLimiterIntegrationTest.java:566`,
  `ISSUES.md:7`). `RateLimitManager.java:63` also reads `parameters.get("capacity")` directly,
  while the fallback path uses the safe `getLimitFromParameters()` — same rule, two behaviours.
- **Fix:** Validate the parameter map before use: a per-algorithm required-key list, and a
  `400` with the missing key name when it is absent. Accept only the canonical names
  (`capacity`, `refillRate`, `maxRequests`, `windowSize`, `windowTime`, `flowRate`) and say so
  in the error message.
- **Verify:** POST a config with `"parameters": {"leakRate": 5}` and a LEAKY_BUCKET algorithm —
  expect 400, not 500.

### 7. A config with no algorithm makes every request from that IP fail
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:143-153`, `src/main/java/com/vikas/rate_limiter/RateLimitConfigEntity.java:37`

- **Problem:** `POST /api/config/v2` takes the entity straight from the request body with no
  validation, so `algorithm` can be null. `findAlgorithm(null)` runs `switch` on null and
  throws `NullPointerException`. Every later request from that IP and endpoint hits the same
  broken config and 500s. The user can also store an unknown enum name.
- **Fix:** Validate the entity on write (`@NotNull` on `algorithm` and `parameters`, plus a
  per-algorithm parameter check), and in `findAlgorithm()` throw a clear
  `IllegalArgumentException` for null instead of a bare NPE.
- **Verify:** POST `/api/config/v2` without `algorithm` — expect 400.

### 8. Redis or Mongo failures in the filter return a raw 500, not the 503 handler
`src/main/java/com/vikas/rate_limiter/filter/RateFilter.java:69`, `src/main/java/com/vikas/rate_limiter/errorHandler/GlobalErrorHandler.java:23`

- **Problem:** `@ControllerAdvice` only handles exceptions thrown inside the controller. The
  limiter runs in a servlet filter, so its exceptions never reach `GlobalErrorHandler` — the
  `RedisConnectionFailureException` handler never fires for limiter requests. The client gets
  a container error page with a 500.
- **Fix:** Catch the failure inside `RateFilter.doFilterInternal` and answer with 503 and a
  short message. Decide the policy explicitly: fail closed (503) is safest for a limiter.
- **Verify:** Stop Redis, send a request — expect 503 with a JSON body, not a 500 stack page.

### 9. Anyone can set anyone's rate limit (no auth on the config API)
`src/main/java/com/vikas/rate_limiter/controllers/TestController.java:42-59`

- **Problem:** Both config endpoints are open. The request body carries the `ip` field, so a
  caller can set the limit for any IP, including another user's, or set their own IP to
  `capacity: 2147483647` and rate limit nothing. This is the one control that protects the
  whole service.
- **Fix:** Put an API key check on `/api/config/**` (a shared secret from config/env is enough
  for this project — no Spring Security needed). Ignore any `ip` in the body and always use
  the caller's own IP, or require admin rights to set another IP's limit.
- **Verify:** Call `/api/config` without the key — expect 401/403.

### 10. All actuator endpoints are public
`src/main/resources/application.yaml:71-77`

- **Problem:** `management.endpoints.web.exposure.include: "*"` exposes `/actuator/env`,
  `/actuator/configprops`, `/actuator/mappings`, `/actuator/heapdump`, `/actuator/threaddump`
  and `/actuator/loggers` (which accepts POSTs to change log levels at runtime). With
  `show-details: always` the health endpoint also leaks internal state. None of this is
  needed to run the limiter.
- **Fix:** Expose only what is used: `include: health,info,prometheus,metrics`. Keep
  `show-details: never` for anything but a local profile.
- **Verify:** `curl http://localhost:8080/actuator/env` must return 404.

### 11. The client controls its own IP through `X-Forwarded-For` (bypass)
`src/main/java/com/vikas/rate_limiter/utils/IpUtil.java:43-47`

- **Problem:** When the request comes from a trusted proxy, the code takes the **first** IP in
  `X-Forwarded-For`. The first entry is the one the client wrote; the proxy appends the real
  one. A client that sends `X-Forwarded-For: 9.9.9.9` gets a fresh bucket on every request
  and is never limited. The code even logs "possible spoofing" and then uses the value anyway
  (`IpUtil.java:56-58`).
- **Fix:** Walk the list from the right and take the first address that is not a trusted
  proxy. That is the address the closest trusted proxy saw.
- **Verify:** Behind the proxy, send 20 requests with a rotating `X-Forwarded-For` — they must
  still share one bucket.

### 12. A trusted proxy can stop being recognised (everyone shares one bucket)
`src/main/java/com/vikas/rate_limiter/utils/IpUtil.java:135-171`

- **Problem:** `isIpInRange` compares raw bytes. An IPv4-mapped IPv6 remote address
  (`::ffff:127.0.0.1`, 16 bytes) checked against the CIDR `127.0.0.1` (4 bytes) compares the
  wrong bytes and returns false. The proxy is then not trusted, the header is ignored, and
  every client looks like the proxy itself — one user can exhaust the bucket for everyone.
- **Fix:** Normalise both addresses to `InetAddress.getByName(...).getAddress()` after
  stripping the IPv4-mapped prefix, and compare only when the lengths match.
- **Verify:** Unit test `isIpInRange("::ffff:127.0.0.1", "127.0.0.1")` — it must be true.

### 13. One lock per algorithm serialises the whole application
`src/main/java/com/vikas/rate_limiter/algorithm/TokenBucketRateLimitAlgorithm.java:36` (same in the other three)

- **Problem:** `acceptRequest` is `synchronized` on a singleton bean. Every request from every
  user queues behind one lock per algorithm, so throughput is capped at one request per Redis
  round trip (~1 ms), i.e. roughly 1,000 requests/second for the whole service. The Redis Lua
  scripts are already atomic, so the lock buys nothing.
- **Fix:** Delete `synchronized` from all four `acceptRequest` methods. The scripts are the
  atomicity guarantee.
- **Verify:** Re-run the k6 suite (`k6-tests/run-all-tests.sh`) before and after and compare
  `http_req_duration` p95.

### 14. Per-endpoint metrics grow without limit
`src/main/java/com/vikas/rate_limiter/filter/RateFilter.java:35,47-57`

- **Problem:** `endpointCounters` is keyed by the raw request URI and never evicted. A client
  that requests `/api/items/1`, `/api/items/2`, ... creates one Micrometer counter and one
  Prometheus time series per URL. That is unbounded memory growth and a Prometheus scrape
  that grows forever.
- **Fix:** Key the counter by the configured endpoint path (the same value the limiter uses
  for the route), not the raw URI. If the raw URI must be used, cap the map size.
- **Verify:** Hit 1000 distinct URLs, then check `/actuator/prometheus` — the series count must
  stay flat.

---

## P1 — Should fix (risky code, wrong numbers, dead code)

### 15. The rate limit key is the raw URI, so path parameters create unlimited buckets
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:90-99`

- **Problem:** `buildKey(ip, uri)` uses `req.getRequestURI()`. For `/api/orders/1` and
  `/api/orders/2` the client gets two separate buckets and can multiply its rate by the number
  of IDs it uses. It also fills Redis with one key per resource.
- **Fix:** Use the matched endpoint pattern (from `EndpointConfigService`, item 2) as the key
  part, falling back to the URI when no pattern matches.

### 16. Every request writes two INFO log lines
`src/main/java/com/vikas/rate_limiter/filter/RateFilter.java:67`, `src/main/java/com/vikas/rate_limiter/config/ConfigurationStoreService.java:36-38,61`

- **Problem:** `log.info("Request received from IP ...")` runs on every request, and the config
  store logs the entire config map on every write. At the assumed load this is the bulk of the
  I/O, and client IPs land in the logs.
- **Fix:** Drop the per-request line to `debug`. Remove the whole-map log lines.

### 17. No test exercises the Lua scripts, which is why item 4 survived
`src/test/java/com/vikas/rate_limiter/algorithm/*`

- **Problem:** Every algorithm test mocks `StringRedisTemplate` and asserts on the values it
  was told to return. The scripts themselves are never run, so the sliding window bug, the
  token truncation and the WRONGTYPE collision were all invisible.
- **Fix:** Add one test class that runs the four scripts against the Testcontainers Redis and
  asserts on real behaviour: burst allowed up to the limit, blocked after, refill over time,
  window expiry.

### 18. The token bucket has no tests at all
`src/test/java/com/vikas/rate_limiter/algorithm/TokenBucketTest.java`

- **Problem:** The whole file is commented out (607 lines of `//`). The token bucket is the
  default algorithm and has zero coverage.
- **Fix:** Delete the commented file and write the real test as part of item 17.

### 19. The integration test starts a Mongo container the app never uses
`src/test/java/com/vikas/rate_limiter/RateLimiterIntegrationTest.java:64-70`

- **Problem:** The test sets `spring.data.mongodb.host`, but the app reads
  `spring.mongodb.uri` (`MongoConfiguration.java:17`, `application.yaml:2-3`). The container is
  ignored and the test silently talks to `localhost:27017`. If nothing is running there, the
  test fails with a connection error that looks like a code bug. The container image
  (`mongo:6.0`) also differs from compose (`mongo:9.0`).
- **Fix:** Set `spring.mongodb.uri` in `@DynamicPropertySource` to the container's mapped port,
  and use the same Mongo version as compose.

### 20. The Redis host in the YAML is not a real Spring Boot property
`src/main/resources/application.yaml:6-8`

- **Problem:** Spring Boot binds `spring.data.redis.host`, not `spring.redis.host`. The value
  is ignored, so the app always talks to `localhost:6379`. It works on this machine by luck
  and breaks the moment the app runs in Docker next to the `redis` service.
- **Fix:** Rename the keys to `spring.data.redis.host` and `spring.data.redis.port`.

### 21. The configured Redis TTL is never used
`src/main/java/com/vikas/rate_limiter/algorithm/TokenBucketRateLimitAlgorithm.java:52`, `src/main/java/com/vikas/rate_limiter/algorithm/LeakyBucketRateLimitAlgorithm.java:36`

- **Problem:** The TTL is hardcoded as the string `"600000"` in the algorithms, while
  `rate-limit.redis.ttl` (and a test asserting it) exist in the properties. Changing the
  config does nothing. The units also differ per algorithm: the bucket scripts use `PEXPIRE`
  (milliseconds) and the fixed counter uses `EXPIRE` (seconds).
- **Fix:** Inject `RateLimiterProperties` into the algorithms and pass
  `props.getRedis().getTtl()`. State the unit in the property name or the comment.

### 22. The `X-RateLimit-Remaining` and `X-RateLimit-ResetOn` headers are wrong for three of four algorithms
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:111-141`

- **Problem:**
  - Sliding window: the script returns the count *before* adding the current request, so after
    one allowed request the header still says the full limit.
  - Leaky bucket: the script returns the queue depth, but the header shows it as "remaining".
  - Token bucket and leaky bucket: the scripts return two values, so `computeResetOn` falls
    through to `System.currentTimeMillis()` — the reset header says "now", which means nothing.
  - Token bucket: Redis truncates the Lua float when replying, so 3.5 tokens are reported as 3
    (checked against Redis: stored `3.5`, returned `3`).
- **Fix:** Return the missing values from the Lua scripts (fixed window already returns the TTL)
  and compute each header from the algorithm's real semantics.

### 23. Dead code that costs reading time
`src/main/java/com/vikas/rate_limiter/service/ConfigurationStoreService.java`, `src/main/java/com/vikas/rate_limiter/utils/TestClock.java`, `src/main/java/com/vikas/rate_limiter/config/MetricsConfig.java:92-105`

- **Problem:**
  - `service.ConfigurationStoreService` has one unused field and is not even a Spring bean.
  - `config.ConfigurationStoreService` is write-only (item 3).
  - `utils.TestClock` is never used.
  - `cacheHitsCounter` and `cacheMissesCounter` are registered but never incremented, so they
    always report 0.
  - `spring.cache.type: redis` in the YAML: Spring Cache is never used.
  - `RateLimiterProperties.getEndpointConfig()` and `EndpointConfigService` are unused.
  - Unused imports in `FixedCounterRateLimitAlgorithm.java:3` and
    `SlidingWindowRateLimitAlgorithm.java:3-4`.
- **Fix:** Delete the dead classes and counters. Keep `EndpointConfigService` only if item 2
  uses it.

### 24. Two classes with the same name in two packages
`src/main/java/com/vikas/rate_limiter/config/ConfigurationStoreService.java` and `src/main/java/com/vikas/rate_limiter/service/ConfigurationStoreService.java`

- **Problem:** Same simple name, different packages, both called "the configuration store".
  Every import has to be checked, and one of them is empty.
- **Fix:** After item 3, keep exactly one and name it for what it does
  (`MongoConfigStore` / `InMemoryConfigStore`).

### 25. Error responses leak internal messages
`src/main/java/com/vikas/rate_limiter/errorHandler/GlobalErrorHandler.java:30,52-58`

- **Problem:** `e.getMessage()` is sent to the client. A Mongo connection error message can
  contain the connection URI, which contains the username and password.
- **Fix:** Log the full exception, return a fixed message plus a request id.

### 26. Database credentials are committed in the config file
`src/main/resources/application.yaml:3`

- **Problem:** `mongodb://admin:password@localhost:27017/...` is in the repo. These are the
  same credentials compose uses, so they are the real ones.
- **Fix:** Move to an environment variable: `uri: ${MONGO_URI:mongodb://localhost:27017/rate_limiter_db}`.

### 27. `RateLimitManager.evaluateRequest` repeats itself
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:44-88`

- **Problem:** The Mongo branch and the fallback branch each build the decision the same way
  (allowed, limit, remaining, resetOn) with only the algorithm and parameters changing. The
  branch also reads the limit with a different rule than the fallback branch (item 6).
- **Fix:** Extract one method `decide(RateLimitAlgorithm algo, Map<String,Integer> params, String key)`
  and call it from both paths. The branch shrinks to "where does the config come from".

### 28. `@Data` on classes with final fields, and raw `RedisScript<List>`
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:24`, `src/main/java/com/vikas/rate_limiter/algorithm/*.java`, `src/main/java/com/vikas/rate_limiter/algorithm/RateLimitAlgorithm.java:12`

- **Problem:** `@Data` generates setters, `equals` and `hashCode` for singletons that are never
  set or compared. `RedisScript<List>` is a raw type, so every use is an unchecked warning.
- **Fix:** Use `@Getter` or nothing on the singletons, and write `RedisScript<List<Long>>`.

### 29. `getScript()` should not be part of the algorithm interface
`src/main/java/com/vikas/rate_limiter/algorithm/RateLimitAlgorithm.java:12`

- **Problem:** The interface exposes the Lua script of each implementation. It is only used
  inside the implementation, and it forces every new algorithm to publish its script.
- **Fix:** Move `getScript()` into each class as a private method and drop it from the
  interface.

---

## P2 — Nice to have (features and polish)

### 30. The user tier is hardcoded to `"free"`, so tier limits never apply
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:50`

- **Problem:** The lookup always asks for tier `"free"`. The YAML and the entity both support
  tiers, but a premium config is never found. There is no way to know the tier of a request
  because there is no authentication.
- **Fix:** Resolve the tier from the request (API key header, JWT claim, or a signed token)
  and use that value in the lookup and in the Redis key. Until there is auth, drop the tier
  column instead of pretending it works.

### 31. The 429 answer is plain text and has no `Retry-After`
`src/main/java/com/vikas/rate_limiter/filter/RateFilter.java:83-86`

- **Problem:** Every other error in the app is JSON, but the rate limit answer is
  `text/plain` with an exclamation mark, and it does not tell the client when to come back.
- **Fix:** Return the same `ErrorResponse` JSON as the rest of the API and add
  `Retry-After` with the seconds until the window resets.

### 32. The load tests do not test what they claim to
`k6-tests/load-test-token-bucket.js:30-44`, `k6-tests/benchmark-comparison.js:90`, `k6-tests/burst-test.js:29`

- **Problem:** The scripts post `{"Refill Rate": 10, "Max Capacity": 100}` to `/api/config`.
  The code expects `refillRate` and `capacity`, and `/api/config` has no effect anyway
  (item 3). So all four "algorithm" benchmarks actually measure the fallback token bucket.
  The numbers in `METRICS_AND_SHOWCASE.md` come from runs like this.
- **Fix:** Fix the parameter names, post to the endpoint that works after item 3, and verify
  that the response shows the algorithm under test before recording numbers.

### 33. The app is not in the compose file
`compose.yaml`

- **Problem:** Compose starts Redis, Mongo, Prometheus and Grafana but not the service. The
  one-command local setup in the README does not exist.
- **Fix:** Add an `app` service built from a Dockerfile, on the same network, with
  `spring.data.redis.host=redis` (after item 20) and `MONGO_URI` pointing at the mongo service.

### 34. No config cache, so a rate limit lookup costs two round trips
`src/main/java/com/vikas/rate_limiter/RateLimitManager.java:49-50`

- **Problem:** Part of item 1. Even with a cache, every request still reads the config.
- **Fix:** One small in-memory map from `(ip, endpoint, tier)` to config, filled at startup and
  refreshed on a timer or on write. A TTL cache library is optional — a `ConcurrentHashMap`
  with a refresh timestamp is enough.

### 35. Health check does not cover Redis or Mongo
`src/main/resources/application.yaml:75-77`

- **Problem:** The health endpoint reports the app is up even when Redis and Mongo are down,
  which are exactly the dependencies that break requests.
- **Fix:** Turn on the Redis and Mongo health indicators (`management.health.redis.enabled`,
  `management.health.mongo.enabled`) and show details only locally.

### 36. Swagger/OpenAPI is missing but the docs point at it
`README.md:44`, `src/main/java/com/vikas/rate_limiter/filter/RateFilter.java:42`

- **Problem:** The filter already excludes `/swagger` and `/v3/api-docs`, but there is no
  Swagger dependency, so those paths are dead.
- **Fix:** Add `springdoc-openapi` if the API docs are wanted; otherwise remove the exclusions
  and the README claim.

### 37. The README describes an older version of the code
`README.md:386,395-405,453-457,466`

- **Problem:** It says each IP gets its own algorithm instance (they are shared singletons),
  that the default is a fixed counter of 5 per 10 seconds (it is the YAML token bucket), that
  the limiter is IP-based only (it is IP + URI), and it names a method
  (`getAlgoWithIp`) that does not exist (`findAlgorithm`).
- **Fix:** Update the "How It Works" and FAQ sections to match the code.

### 38. Repository hygiene
`test-output.log`, `rate-limit_testing_scripts/TokenBucketRaceTest.class`

- **Problem:** A 261 KB log file and a compiled `.class` file are committed.
- **Fix:** Delete them and add `*.log` and `*.class` to `.gitignore`.

### 39. Two synopsis files with different content
`synopsis.md`, `SYNOPSIS.md`, `RATE_LIMITER.md`

- **Problem:** They describe the old in-memory implementation and contradict each other.
  `ISSUES.md:32-33` already tracks this.
- **Fix:** Keep one, mark the others as historical, or delete them.

---

## Order of work

1. **Make it correct:** items 1, 2, 3, 4, 5, 6, 7, 8.
2. **Make it safe:** items 9, 10, 11, 12.
3. **Make it fast:** items 13, 14, 15, 16.
4. **Make it trustworthy:** items 17, 18, 19, 20, 21, 22.
5. **Make it clean:** items 23 to 29.
6. **Then the features:** items 30 to 39.

## Not checked

- The Spring Boot 4.0.1 / Mongo / Prometheus setup was not run end to end in a container.
- The Grafana dashboard JSON was not verified against the real metric names.
- The documentation files (`DESIGN_DOCUMENT.md`, `SRS.md`, `HLD_DESIGN.md`) were skimmed for
  context only; their accuracy is tracked in `ISSUES.md`.
- No load numbers were produced; the k6 suite needs the app running and a fixed item 32.
