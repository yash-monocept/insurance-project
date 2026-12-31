# Partner Callback Queue — Infrastructure as Code (Terraform)

This directory contains Terraform for the production SQS queue topology used by
the partner callback flow (ADR-0005, PARTNER_INTEGRATION.md section 7).

## What is provisioned

| Resource | Name | Purpose |
|----------|------|---------|
| SQS queue | `partner-callbacks` | Main callback queue (standard, 4-day retention, 60s visibility) |
| SQS queue | `partner-callbacks-dlq` | Dead-letter queue (14-day retention) |
| SQS redrive policy | `maxReceiveCount = 3` | Moves messages to DLQ after 3 failed receives |
| Queue policy | Scoped to partner AWS principal | `sqs:SendMessage` only, with `aws:SourceArn` account condition |
| SNS topic | `partner-integration-alerts` | Alarm delivery target (optional email subscription) |
| CloudWatch alarm | `partner-callbacks-dlq-not-empty` | Pages when DLQ `ApproximateNumberOfMessagesVisible >= 1` |
| CloudWatch metric filter + alarm | `IntegrationTimeouts` | Matches `event=integration_timeout` logs; alarms on first timeout |
| CloudWatch metric filter + alarm | `IntegrationSubmitFailures` | Matches `event=integration_submit_failed` logs; alarms at >= 5 in 5 minutes |

## Prerequisites

- Terraform >= 1.5
- AWS credentials (SDK default provider chain)
- The partner's AWS account ID (for the queue policy principal)

## Usage

```bash
cd infra/terraform

# Review the plan
terraform plan -var="partner_aws_account_id=123456789012"

# Apply
terraform apply -var="partner_aws_account_id=123456789012"
```

## Variables

| Variable | Description | Default |
|----------|-------------|---------|
| `partner_aws_account_id` | The partner's AWS account ID (granted `sqs:SendMessage`) | required |
| `region` | AWS region | `us-east-1` |
| `queue_name` | Main callback queue name | `partner-callbacks` |
| `dlq_name` | Dead-letter queue name | `partner-callbacks-dlq` |
| `alert_topic_name` | SNS topic name for alarms | `partner-integration-alerts` |
| `alert_email` | Optional email subscribed to the alarm topic | `""` |
| `log_group_name` | CloudWatch log group containing application logs (metric filters match structured `event=` lines) | `/aws/application/insurance-management-system` |

## Outputs

| Output | Description |
|--------|-------------|
| `callback_queue_url` | URL of the `partner-callbacks` queue |
| `callback_queue_arn` | ARN of the `partner-callbacks` queue |
| `dlq_queue_url` | URL of the dead-letter queue |
| `dlq_queue_arn` | ARN of the dead-letter queue |
| `alert_topic_arn` | SNS topic receiving partner integration alarms |
| `dlq_depth_alarm_name` | CloudWatch alarm for DLQ depth >= 1 |
| `callback_timeout_alarm_name` | CloudWatch alarm for callback timeouts |
| `submit_failures_alarm_name` | CloudWatch alarm for submit failure bursts |

## Alarm handling

See [`docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md`](../../docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md)
for triage steps. Application metrics are exposed on `/actuator/prometheus`
(ADMIN role required; `/actuator/health` is public) and use the
`integration.*` metric names documented in the runbook.

## Security

- The queue policy allows only the partner's AWS principal to `sqs:SendMessage`.
- The Lambda execution role (provisioned separately in M8) is granted
  `ReceiveMessage`, `DeleteMessage`, and `GetQueueAttributes`.
- No `sqs:*` wildcard permissions are granted.

## Notes

- Queues are standard (non-FIFO). If ordered delivery per correlation is
  required, switch to FIFO with `MessageGroupId = correlationId` (see open
  question #4 in PARTNER_INTEGRATION.md).
- DLQ messages should be alarmed on (depth >= 1) and replayed manually after a
  fix (M9/M11).
