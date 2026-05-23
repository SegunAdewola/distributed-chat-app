# JMeter benchmarks

Read-path load tests for the metrics API. Run a write workload first
(`scripts/07_run_baseline_500k.sh` or any client run) so Cassandra has
data to query.

## Plans

| File                    | Workload                                                 |
|-------------------------|----------------------------------------------------------|
| `metrics-api-test.jmx`  | 1000 concurrent users, 5 minutes, all five endpoints     |

Endpoints exercised by the plan:

- `GET /api/metrics/room/{roomId}/messages`
- `GET /api/metrics/user/{userId}/history`
- `GET /api/metrics/analytics/active-users`
- `GET /api/metrics/analytics/top-rooms`
- `GET /api/metrics/analytics/top-users`

## Run

```bash
jmeter -n \
  -t jmeter/metrics-api-test.jmx \
  -JSERVER_HOST=<alb-dns-or-server-ip> \
  -JSERVER_PORT=80 \
  -l results/jmeter-results.jtl \
  -e -o results/jmeter-report/
```

Open `results/jmeter-report/index.html` for the summary table.
