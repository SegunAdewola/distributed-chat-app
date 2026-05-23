# JMeter Setup Guide (macOS)

## Installation

### Option 1: Homebrew (fastest)
```bash
brew install jmeter
```

After install, JMeter is available as `jmeter` in your terminal.

### Option 2: Manual Download
1. Go to https://jmeter.apache.org/download_jmeter.cgi
2. Download the .tgz file under "Binaries" (apache-jmeter-5.6.3.tgz or latest)
3. Extract it:
   ```bash
   cd ~/Downloads
   tar -xzf apache-jmeter-5.6.3.tgz
   ```
4. Add to PATH (optional):
   ```bash
   export PATH="$HOME/Downloads/apache-jmeter-5.6.3/bin:$PATH"
   ```

### Verify Installation
```bash
jmeter --version
```
You should see something like "Apache JMeter 5.6.3". You need Java 8+ installed (you already have Java 17).

## Running Our Test Plan

### GUI Mode (to inspect or modify the test plan)
```bash
jmeter -t ~/Downloads/distributed-chat-app/jmeter/metrics-api-test.jmx
```
This opens a graphical window where you can see the Thread Group, HTTP requests, and listeners. You can adjust thread count, duration, and server host here.

### Non-GUI Mode (for actual load testing, always use this)
```bash
# Run against your server (update host and port)
jmeter -n \
  -t ~/Downloads/distributed-chat-app/jmeter/metrics-api-test.jmx \
  -JSERVER_HOST=<your-alb-dns-or-server-ip> \
  -JSERVER_PORT=80 \
  -l ~/Downloads/distributed-chat-app/results/results.jtl \
  -e -o ~/Downloads/distributed-chat-app/results/report/
```

Flags:
  -n          = non-GUI mode (required for real tests, GUI mode skews results)
  -t          = path to test plan file
  -JSERVER_HOST = override the SERVER_HOST variable in the test plan
  -JSERVER_PORT = override the SERVER_PORT variable in the test plan
  -l          = output file for raw results (.jtl)
  -e -o       = generate HTML report in the specified directory

### Reading Results

After the test finishes, open the HTML report:
```bash
open ~/Downloads/distributed-chat-app/results/report/index.html
```

Key things to look at:
  - "Statistics" table: avg, p95, p99, throughput per endpoint
  - "Response Times Over Time" chart: shows latency trends
  - "Throughput" chart: requests/sec over the test duration
  - Error %: should be 0% ideally

### Quick Local Test (before deploying to EC2)

If you want to test locally first:
1. Start your server locally (needs Cassandra and RabbitMQ running)
2. Run a small JMeter test:
   ```bash
   jmeter -n \
     -t ~/Downloads/distributed-chat-app/jmeter/metrics-api-test.jmx \
     -JSERVER_HOST=localhost \
     -JSERVER_PORT=8080 \
     -l /tmp/jmeter-local.jtl \
     -e -o /tmp/jmeter-local-report/
   ```

### Troubleshooting

"Address already in use": Another JMeter instance is running. Kill it:
  pkill -f jmeter

"Connection refused": Server is not running or wrong host/port.

"No data in report": The test ran but all requests failed. Check server logs.

"Java not found": Ensure JAVA_HOME is set:
  export JAVA_HOME=$(/usr/libexec/java_home)
