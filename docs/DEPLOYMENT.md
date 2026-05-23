# Deployment

This guide covers an AWS-based deployment using the scripts in `scripts/`.
For local development with brokers running on the same machine, just build
the three modules and run the jars directly.

## Prerequisites

- AWS account with permission to create EC2 instances, security groups,
  and an Application Load Balancer in `us-west-2`.
- AWS CLI configured (or session credentials exported).
- An EC2 key pair. The scripts assume the matching private key is
  available at the path stored in `PEM_KEY` in `scripts/config.env`.
- Java 17 and Maven on the workstation that builds the jars.

## Configure

Copy the template and fill in your values:

```bash
cp scripts/config.env.example scripts/config.env
```

`scripts/config.env` is gitignored. Edit it to point at your key, the
desired AWS region, and (after you provision them) the instance ids and
IPs that the scripts populate.

## Build

```bash
cd server   && mvn package -DskipTests && cd ..
cd consumer && mvn package -DskipTests && cd ..
cd client   && mvn package -DskipTests && cd ..
```

## Provision and deploy

The numbered scripts in `scripts/` run in order and persist progress to
`scripts/.deploy_state`, so each can be rerun without redoing earlier
phases.

```bash
bash scripts/deploy_all.sh
```

Or step by step:

```bash
bash scripts/01_setup_rabbitmq.sh
bash scripts/02_setup_alb.sh
bash scripts/03_setup_cassandra.sh
bash scripts/04_deploy_consumer.sh
bash scripts/05_setup_metrics_api.sh
bash scripts/06_verify_e2e_persistence.sh
bash scripts/setup_redis.sh
```

After deployment the URLs to know are:

- RabbitMQ management UI: `http://<rabbitmq-public-ip>:15672`
- Consumer health: `http://<consumer-public-ip>:8081/health`
- Server health (per instance): `http://<server-public-ip>:8080/health`
- Metrics API (through the load balancer): `http://<alb-dns>/api/metrics/*`

## Load tests

The numbered test scripts run the load client against the deployed
cluster:

```bash
bash scripts/07_run_baseline_500k.sh
bash scripts/08_batch_tuning.sh
bash scripts/09_stress_test_1m.sh
bash scripts/10_endurance_30min.sh
```

JMeter test plans for the read path live in `jmeter/`. See
`jmeter/SETUP_GUIDE.md` for how to run them in non-GUI mode and produce
HTML reports.

## Tear down

Stop or terminate the EC2 instances through the AWS console or with the
AWS CLI:

```bash
aws ec2 stop-instances --instance-ids \
  "$RABBITMQ_INSTANCE_ID" \
  "$SERVER_1_INSTANCE_ID" "$SERVER_2_INSTANCE_ID" \
  "$SERVER_3_INSTANCE_ID" "$SERVER_4_INSTANCE_ID" \
  "$CONSUMER_INSTANCE_ID" "$CASSANDRA_INSTANCE_ID"
```
