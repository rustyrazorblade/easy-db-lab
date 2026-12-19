# Lab Plan Fragment: Synthetic Trace Fixtures (F4 and F5)

Reused by every tracing change's QA (`tracing-search`, `tracing-span-metrics`, `tracing-get`, `tracing-aggregate`).  Run it from a plan after `up`, with `$EDB` set.  It needs `jq` on the laptop and the workspace `bin/curl` wrapper, which routes the push through the cluster's tunnel.

## Fixtures

- **F4**: one trace of service `qa-synthetic`.  A root span with 240 children of one operation (`fan-out`), each with 2 children (`leaf`), then a sequential pair under the root that starts after the fan-out ends: a 300 ms `call` and a 20 ms `retry` that is the last span to end.  Exactly one error span (the first `leaf` of child 0).  Children alternate between `host.name` `app0` and `app1`.  Total 1 + 240 + 480 + 2 = 723 spans.
- **F5**: 100 one-span traces of service `qa-slow`, 98 of 5 ms and 2 of 12 s.

Timestamps are current: Tempo never indexes a span older than 2 minutes at ingest, so build and push in one run.  A trace is searchable about 30 seconds after the push.  Run it once per cluster: F4 must have no earlier span of `qa-synthetic`.

## Script

```bash
set -eu
WS=$(dirname "$EDB")
CTL_IP=$($EDB ip --private control0 | tail -1)
OUT=$(mktemp -d)
NOW_NS=$(( $(date +%s) * 1000000000 ))
MS=1000000

# One OTLP/HTTP JSON body from a flat span list on stdin ([{traceId,spanId,parentSpanId,name,start,end,error,host}]).
# $1 = service name.
otlp() {
  jq -c --arg svc "$1" '{resourceSpans: [{
    resource: {attributes: (
      [{key: "service.name", value: {stringValue: $svc}}]
      + ([.[0].host // empty] | map({key: "host.name", value: {stringValue: .}})))},
    scopeSpans: [{scope: {name: "qa"}, spans: map({
      traceId, spanId, parentSpanId, name, kind: 1,
      startTimeUnixNano: (.start | tostring), endTimeUnixNano: (.end | tostring)}
      + (if .error then {status: {code: 2, message: "synthetic error"}} else {} end))}]}]}'
}

# F4: spans are grouped per host, because host.name is a resource attribute.
TRACE=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
jq -n -c --arg t "$TRACE" --argjson now "$NOW_NS" --argjson ms "$MS" '
  def id(n): (n | tostring | ("0000000000000000" + .)[-16:]);
  ($now - 60000 * $ms) as $t0
  # Fan-out: child i runs in [t0+10ms+i*0.1ms, +5ms]; the fan-out ends before the sequential pair starts.
  | ([range(0; 240)] | map({i: ., s: ($t0 + 10 * $ms + . * 100000), host: (if . % 2 == 0 then "app0" else "app1" end)})) as $kids
  | ($kids | map(.s + 5 * $ms) | max) as $fanEnd
  | ($fanEnd + 1 * $ms) as $callStart
  | ($callStart + 300 * $ms) as $callEnd
  | ($callEnd + 1 * $ms) as $retryStart
  | ($retryStart + 20 * $ms) as $retryEnd
  | [{traceId: $t, spanId: "0000000000000001", parentSpanId: "", name: "root", start: $t0, end: ($retryEnd + 1 * $ms), error: false, host: "app0"}]
    + ($kids | map({traceId: $t, spanId: id(100 + .i), parentSpanId: "0000000000000001", name: "fan-out", start: .s, end: (.s + 5 * $ms), error: false, host: .host}))
    + ($kids | map(. as $k | [0, 1] | map({traceId: $t, spanId: id(1000 + $k.i * 2 + .), parentSpanId: id(100 + $k.i), name: "leaf", start: ($k.s + 1 * $ms), end: ($k.s + 2 * $ms), error: ($k.i == 0 and . == 0), host: $k.host})) | add)
    + [{traceId: $t, spanId: id(5000), parentSpanId: "0000000000000001", name: "call", start: $callStart, end: $callEnd, error: false, host: "app0"},
       {traceId: $t, spanId: id(5001), parentSpanId: "0000000000000001", name: "retry", start: $retryStart, end: $retryEnd, error: false, host: "app0"}]
' > "$OUT/f4-spans.json"

SPANS=$(jq 'length' "$OUT/f4-spans.json")
ERRS=$(jq '[.[] | select(.error)] | length' "$OUT/f4-spans.json")
[ "$SPANS" = 723 ] || { echo "F4 has $SPANS spans, want 723"; exit 1; }
[ "$ERRS" = 1 ] || { echo "F4 has $ERRS error spans, want 1"; exit 1; }

# One request per host.
for H in app0 app1; do
  jq -c --arg h "$H" '[.[] | select(.host == $h)]' "$OUT/f4-spans.json" | otlp qa-synthetic > "$OUT/f4-$H.json"
done

# F5: 98 traces of 5 ms and 2 of 12 s.
jq -n -c --argjson now "$NOW_NS" --argjson ms "$MS" '
  [range(0; 100)] | map(. as $i
    | (if $i < 2 then 12000 else 5 end) as $d
    | {traceId: ("5" + ("000000000000000000000000000000" + ($i | tostring))[-31:]),
       spanId: ("0000000000000000" + ($i + 1 | tostring))[-16:],
       parentSpanId: "", name: "slow-op", start: ($now - 30000 * $ms), end: ($now - 30000 * $ms + $d * $ms),
       error: false, host: "app0"})' > "$OUT/f5-spans.json"
[ "$(jq 'length' "$OUT/f5-spans.json")" = 100 ] || { echo "F5 does not have 100 spans"; exit 1; }
# Each F5 span is its own trace, so one request carries them all (one resourceSpans, 100 traces).
jq -c '.' "$OUT/f5-spans.json" | otlp qa-slow > "$OUT/f5.json"

# Push.  200 is success; anything else prints the body and stops.
for F in f4-app0 f4-app1 f5; do
  CODE=$("$WS/bin/curl" -sS -o "$OUT/$F.resp" -w '%{http_code}' -X POST \
    -H 'Content-Type: application/json' --data-binary "@$OUT/$F.json" \
    "http://$CTL_IP:4318/v1/traces")
  [ "$CODE" = 200 ] || { echo "push $F failed: HTTP $CODE"; cat "$OUT/$F.resp"; exit 1; }
done
echo "F4 trace id: $TRACE"
echo "pushed; searchable in about 30 s"
```

## Checks

After about 30 seconds:

```bash
$EDB tracing search --query '{ resource.service.name = "qa-synthetic" }' --json | jq '.traces[0] | {spanCount, errorSpanCount, hosts}'
```

Pass: `spanCount` 723 and `errorSpanCount` 1.  `tracing search -s qa-slow --min-duration 10s` returns exactly 2 traces, and `-s qa-slow --max-duration 1s` returns 98 with `-n 100`.
