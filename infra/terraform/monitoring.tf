# Observability and alerting for the partner callback flow (M11, ADR-0005).
# Alarms publish to one SNS topic; subscribe an email or on-call webhook to
# var.alert_email (optional) or attach the topic to an existing paging system.

resource "aws_sns_topic" "integration_alerts" {
  name = var.alert_topic_name

  tags = {
    Name        = var.alert_topic_name
    Environment = "partner-integration"
  }
}

resource "aws_sns_topic_subscription" "alert_email" {
  count     = var.alert_email == "" ? 0 : 1
  topic_arn = aws_sns_topic.integration_alerts.arn
  protocol  = "email"
  endpoint  = var.alert_email
}

# Metric filter for the structured timeout log emitted by
# CallbackTimeoutSweeper: event=integration_timeout correlationId=... partnerCode=...
resource "aws_cloudwatch_log_metric_filter" "integration_timeouts" {
  name           = "partner-integration-timeouts"
  log_group_name = var.log_group_name
  pattern        = "event=integration_timeout"

  metric_transformation {
    name          = "IntegrationTimeouts"
    namespace     = "InsuranceMS/PartnerIntegration"
    value         = "1"
    default_value = "0"
  }
}

# Metric filter for failed submits/recoveries (event=integration_submit_failed).
resource "aws_cloudwatch_log_metric_filter" "integration_failures" {
  name           = "partner-integration-submit-failures"
  log_group_name = var.log_group_name
  pattern        = "event=integration_submit_failed"

  metric_transformation {
    name          = "IntegrationSubmitFailures"
    namespace     = "InsuranceMS/PartnerIntegration"
    value         = "1"
    default_value = "0"
  }
}

# DLQ depth >= 1 is an immediate page: a message in the DLQ means a callback
# exhausted retries and needs manual review/replay (runbook section 4).
resource "aws_cloudwatch_metric_alarm" "dlq_depth" {
  alarm_name          = "${var.dlq_name}-not-empty"
  alarm_description   = "Partner callback DLQ has at least 1 message. See docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "ApproximateNumberOfMessagesVisible"
  namespace           = "AWS/SQS"
  period              = 60
  statistic           = "Maximum"
  threshold           = 1
  treat_missing_data  = "notBreaching"

  dimensions = {
    QueueName = aws_sqs_queue.dlq.name
  }

  alarm_actions = [aws_sns_topic.integration_alerts.arn]
  ok_actions    = [aws_sns_topic.integration_alerts.arn]

  tags = {
    Name        = "${var.dlq_name}-not-empty"
    Environment = "partner-integration"
  }
}

# One or more callback timeouts in a 5-minute window indicate a partner or
# callback pipeline outage; alert on the first timeout.
resource "aws_cloudwatch_metric_alarm" "callback_timeouts" {
  alarm_name          = "partner-integration-callback-timeouts"
  alarm_description   = "A partner callback timed out (AWAITING_CALLBACK -> TIMED_OUT). See docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "IntegrationTimeouts"
  namespace           = "InsuranceMS/PartnerIntegration"
  period              = 300
  statistic           = "Sum"
  threshold           = 1
  treat_missing_data  = "notBreaching"

  alarm_actions = [aws_sns_topic.integration_alerts.arn]
  ok_actions    = [aws_sns_topic.integration_alerts.arn]

  tags = {
    Name        = "partner-integration-callback-timeouts"
    Environment = "partner-integration"
  }
}

# Submit failure burst alarm (5 failures in 5 minutes).
resource "aws_cloudwatch_metric_alarm" "submit_failures" {
  alarm_name          = "partner-integration-submit-failures"
  alarm_description   = "Five or more partner survey submissions failed in 5 minutes. See docs/runbooks/PARTNER_INTEGRATION_RUNBOOK.md"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = "IntegrationSubmitFailures"
  namespace           = "InsuranceMS/PartnerIntegration"
  period              = 300
  statistic           = "Sum"
  threshold           = 5
  treat_missing_data  = "notBreaching"

  alarm_actions = [aws_sns_topic.integration_alerts.arn]
  ok_actions    = [aws_sns_topic.integration_alerts.arn]

  tags = {
    Name        = "partner-integration-submit-failures"
    Environment = "partner-integration"
  }
}
