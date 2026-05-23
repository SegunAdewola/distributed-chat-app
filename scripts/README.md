# Scripts

AWS provisioning and load test automation for the ChatFlow cluster. All
scripts are designed to be run from the repository root, not from inside
this directory.

Configuration lives in `scripts/config.env` (gitignored). Start by copying
the example template:

```bash
cp scripts/config.env.example scripts/config.env
```

## Phased deployment

| Script                            | Purpose                                                  |
|-----------------------------------|----------------------------------------------------------|
| `01_setup_rabbitmq.sh`            | Install RabbitMQ and create the topic exchange and queues |
| `02_setup_alb.sh`                 | Provision the load balancer and register the servers      |
| `03_setup_cassandra.sh`           | Install Cassandra and apply the schema from `database/`   |
| `04_deploy_consumer.sh`           | Build and deploy the consumer jar                         |
| `05_setup_metrics_api.sh`         | Deploy the server jar to every server instance            |
| `06_verify_e2e_persistence.sh`    | 1k-message smoke test, asserts messages reach Cassandra   |
| `setup_redis.sh`                  | Install Redis on the RabbitMQ instance                    |

`deploy_all.sh` runs the phased scripts in order. Each phase persists
state to `scripts/.deploy_state`, so a re-run skips completed phases.

## Load tests

| Script                       | Workload                                              |
|------------------------------|-------------------------------------------------------|
| `07_run_baseline_500k.sh`    | 500k messages                                          |
| `08_batch_tuning.sh`         | Sweeps batch size and flush interval combinations      |
| `09_stress_test_1m.sh`       | 1m messages                                            |
| `10_endurance_30min.sh`      | 30 minutes of sustained load                           |

## Utilities

| Script                       | Purpose                                                |
|------------------------------|--------------------------------------------------------|
| `start_all_instances.sh`     | Start every stopped EC2 instance in `config.env`       |
| `lib/common.sh`              | Shared helpers (config IO, SSH retry, jar upload, etc.)|
