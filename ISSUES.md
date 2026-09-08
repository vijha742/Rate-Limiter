# Documentation Issues and Critical Findings

This file tracks documentation defects and code/logic mismatches that impact documentation accuracy. Each item is a task to resolve.

## Naming, schema, and parameter mismatches
- [x] Align algorithm enum names across docs and code. Code uses `FIXED_WINDOW` (`src/main/java/com/vikas/rate_limiter/dto/RequestConfigDTO.java`) while docs and examples use `FIXED_COUNTER` (`DESIGN_DOCUMENT.md`, `README.md`). Decide on the canonical enum and update all samples, API specs, and Mongo payloads to match.
- [x] Unify Leaky Bucket parameter naming. Code expects `flowRate` (`src/main/java/com/vikas/rate_limiter/algorithm/LeakyBucketRateLimitAlgorithm.java`), but docs and YAML examples also use `leakRate` (`DESIGN_DOCUMENT.md`, `src/main/resources/application.yaml`). Pick one key and update code, YAML, and docs consistently.
- [x] Fix JSON parameter key casing in API examples. Docs use human-readable keys like `"Refill Rate"` and `"Max Capacity"` (`README.md`, `QUICK_START_METRICS.md`), but code requires `capacity`, `refillRate`, `maxRequests`, `windowSize`, `windowTime`, `flowRate` (`RequestConfigDTO` + algorithm classes). Update examples to match actual keys.
- [x] Align units and field names for windows. Docs mix `windowSize` (seconds) and `windowTime` (milliseconds) in inconsistent places (`DESIGN_DOCUMENT.md`, `README.md`). Code expects `windowSize` for fixed window and `windowTime` for sliding window (`FixedCounterRateLimitAlgorithm.java`, `SlidingWindowRateLimitAlgorithm.java`). Make docs explicit about units and ensure examples match.
- [x] Update Token Bucket/Leaky Bucket parameter types in docs. Docs list floats (`refillRate`, `flowRate`) but `RequestConfigDTO` uses `Map<String, Integer>` and algorithms parse ints. Either update docs to say integers or widen code to accept floats.

## Configuration model mismatches
- [x] Reconcile YAML structure in docs with actual binding. Docs show flat fields under endpoint configs (`capacity`, `refillRate`) but runtime YAML uses a `parameters` map (`src/main/resources/application.yaml`). Update `DESIGN_DOCUMENT.md`, `README.md`, and any config guides to the actual nested format.
- [x] Fix `RateLimiterProperties` schema in docs. Docs claim `EndpointConfig` supports `algorithm` and `parameters` at endpoint level (`DESIGN_DOCUMENT.md`), but code only supports `path` + `userTiers` (`src/main/java/com/vikas/rate_limiter/utils/RateLimiterProperties.java`). Either extend the properties class or correct the docs.
- [x] Resolve `rate-limiter` vs `rate-limit` prefix drift. `YAML_CONFIGURATION.md` describes `rate-limiter` and a different hierarchy, but code and `application.yaml` use `rate-limit` (`RateLimiterProperties.java`, `src/main/resources/application.yaml`). Update or remove the outdated guide.
- [x] Align MongoDB configuration keys. Docs show `spring.data.mongodb.uri` and `authentication-database`, but `application.yaml` uses `spring.mongodb.uri` (`src/main/resources/application.yaml`, `DESIGN_DOCUMENT.md`). Choose one canonical config and update docs + config to match Spring Boot expectations.
- [x] Document Redis TTL and key prefix handling accurately. Docs say `rate-limit.redis.key-prefix` and TTL are used (`DESIGN_DOCUMENT.md`), but code hardcodes TTL in algorithms and never applies `keyPrefix` (`TokenBucketRateLimitAlgorithm.java`, `LeakyBucketRateLimitAlgorithm.java`). Either implement usage or correct docs.

## Behavior and flow mismatches (impacting docs)
- [x] Update docs to reflect actual rate-limit decision flow. Docs describe Mongo → YAML endpoint config → fallback, plus in-memory cache (`DESIGN_DOCUMENT.md`). Code only checks Mongo (hardcoded `userTier = "free"`) and otherwise uses fallback (`RateLimitManager.java`). Either implement the described flow or fix docs.
- [ ] Clarify that `/api/config` (v1) has no effect on enforcement today. `ConfigurationStoreService` is not used by `RateLimitManager`, so runtime config stored by `/api/config` is ignored (`ConfigurationStoreService.java`, `RateLimitManager.java`). Update docs or wire the store into the decision path.
- [x] Correct per-endpoint and per-tier claims. Docs say limits are per IP + endpoint + tier, but code uses Redis key = `ip` only and does not include endpoint or tier (`RateLimitManager.java`, algorithm classes). Decide whether to update keying or adjust docs to match current behavior.
- [x] Fix user tier sourcing. Docs claim tier-based selection, but code hardcodes `"free"` and there is no request-driven tier resolution (`RateLimitManager.java`). Document how tier is determined or implement it.
- [x] Fix `X-RateLimit-ResetOn` semantics. Docs state epoch milliseconds (`DESIGN_DOCUMENT.md`), but code returns TTL seconds for fixed window and `now + 1000` for other algorithms (`RateLimitManager.java`). Update code or docs; also confirm units and meaning.
- [x] Verify `X-RateLimit-Remaining` calculation. Token Bucket and Sliding Window scripts return different semantics than the code assumes; `RateLimitManager` computes `remaining = max - info[1]` for all algorithms (`RateLimitManager.java`). Confirm intended semantics and update docs or logic accordingly.
- [x] Update IP extraction behavior in docs. Docs say to use the rightmost non-private IP in `X-Forwarded-For`, but code picks the first IP and does not skip private ranges (`IpUtil.java`, `DESIGN_DOCUMENT.md`). Align documentation with actual implementation or update the code.
- [x] Update error response examples. Docs show JSON error payloads (`DESIGN_DOCUMENT.md`), but `GlobalErrorHandler` returns plain strings with `ErrorResponse.toString()` (`GlobalErrorHandler.java`). Either serialize JSON or adjust docs.

## Cross-document drift and outdated architecture descriptions
- [x] Refresh README architecture and flow. README describes in-memory algorithm instances, `allowRequest(ip)` method, and optional Redis usage, which no longer matches Redis-Lua based algorithms and `evaluateRequest(ip, endpoint)` (`README.md`, `RateLimitManager.java`). Update the architecture section and flow diagram to match reality.
- [x] Update "Future Scope" claims. README lists rate limit headers and monitoring as future work, but headers and Prometheus/Micrometer are already present (`README.md`, `RateFilter.java`, `MetricsConfig.java`). Mark them as implemented or remove from future scope.
- [ ] Replace outdated academic/project report details. `RATE_LIMITER.md` and `SYNOPSIS.md` describe in-memory algorithm logic (queues, synchronized per-IP instances) that no longer matches Redis/Lua execution and centralized algorithms. Update or scope these docs as historical.
- [ ] Remove or consolidate duplicate synopsis docs (`synopsis.md` vs `SYNOPSIS.md`) to avoid conflicting narratives.

## Minor but notable doc/logic mismatches
- [x] Leaky Bucket Redis hash field names differ: docs use `last_leak_time`, script uses `last_time` (`DESIGN_DOCUMENT.md`, `src/main/resources/scripts/leaky-bucket.lua`). Update docs.
- [x] Swagger exclusion paths: docs list `/swagger-ui/*`, code excludes `/swagger*` (`RateFilter.java`, `DESIGN_DOCUMENT.md`). Document exact exclusion patterns.
- [x] MongoDB "auto-update" fields: docs state `lastAccessedAt` and `accessCount` are updated on query, but code does not update them (`MongoConfigurationStoreService.java`). Update docs or add the behavior.

## Code Enhancements Made
- Added `algorithm` and `parameters` fields to `EndpointConfig` class in `RateLimiterProperties.java`
- Updated `RateLimitManager` to include endpoint in Redis key (via `buildKey()` method)
- Improved `X-RateLimit-ResetOn` calculation to return epoch milliseconds consistently
- Fixed `X-RateLimit-Remaining` calculation to handle different algorithm return formats
- Updated `GlobalErrorHandler` to return proper JSON responses
- Added default values for Redis config in `RateLimiterProperties`