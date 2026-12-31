output "callback_queue_url" {
  description = "URL of the partner-callbacks queue"
  value       = aws_sqs_queue.callbacks.id
}

output "callback_queue_arn" {
  description = "ARN of the partner-callbacks queue"
  value       = aws_sqs_queue.callbacks.arn
}

output "dlq_queue_url" {
  description = "URL of the partner-callbacks-dlq queue"
  value       = aws_sqs_queue.dlq.id
}

output "dlq_queue_arn" {
  description = "ARN of the partner-callbacks-dlq queue"
  value       = aws_sqs_queue.dlq.arn
}

output "alert_topic_arn" {
  description = "ARN of the SNS topic receiving partner integration alarms"
  value       = aws_sns_topic.integration_alerts.arn
}

output "dlq_depth_alarm_name" {
  description = "CloudWatch alarm name for DLQ depth >= 1"
  value       = aws_cloudwatch_metric_alarm.dlq_depth.alarm_name
}

output "callback_timeout_alarm_name" {
  description = "CloudWatch alarm name for callback timeout events"
  value       = aws_cloudwatch_metric_alarm.callback_timeouts.alarm_name
}

output "submit_failures_alarm_name" {
  description = "CloudWatch alarm name for submit failure bursts"
  value       = aws_cloudwatch_metric_alarm.submit_failures.alarm_name
}
