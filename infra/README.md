# Partner Integration Infrastructure

This directory contains infrastructure-as-code and local development tooling for
the partner callback queue (M6).

## Structure

| Path | Purpose |
|------|---------|
| `terraform/` | AWS SQS queue, DLQ, redrive policy, queue policy, SNS alerts and CloudWatch alarms (Terraform) |
| `local/` | ElasticMQ Docker Compose for local development without AWS |
| `lambda/` | Callback bridge Lambda (SQS -> signed internal callback) with Maven tests |
| `../docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md` | On-call runbook for alarms, DLQ replay and timeout recovery |

## Topology (ADR-0005)

```
Partner (AWS)  -->  partner-callbacks  -->  Lambda  -->  MS callback endpoint
                              |--(redrive)-->  partner-callbacks-dlq
```

- Main queue: `partner-callbacks` (standard, 4-day retention, 60s visibility)
- Dead-letter queue: `partner-callbacks-dlq` (14-day retention)
- Redrive: `maxReceiveCount = 3` (messages moved to DLQ after 3 failed receives)

## Feature flag

The partner integration remains disabled by default
(`app.integration.enabled=false`). No queue consumer, Lambda, or HTTP callback
endpoint is active unless the flag is enabled.

## Getting started (local)

```bash
cd infra/local
docker compose up -d
```

ElasticMQ provides an SQS-compatible endpoint on `http://localhost:9324`.

## Getting started (production)

```bash
cd infra/terraform
terraform plan -var="partner_aws_account_id=123456789012"
terraform apply -var="partner_aws_account_id=123456789012"
```
