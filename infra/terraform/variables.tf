variable "region" {
  description = "AWS region"
  type        = string
  default     = "us-east-1"
}

variable "partner_aws_account_id" {
  description = "The partner's AWS account ID (granted sqs:SendMessage on the callback queue)"
  type        = string
}

variable "queue_name" {
  description = "Name of the main callback queue"
  type        = string
  default     = "partner-callbacks"
}

variable "dlq_name" {
  description = "Name of the dead-letter queue"
  type        = string
  default     = "partner-callbacks-dlq"
}

variable "main_queue_retention_days" {
  description = "Retention period for the main callback queue in days"
  type        = number
  default     = 4
}

variable "dlq_retention_days" {
  description = "Retention period for the dead-letter queue in days"
  type        = number
  default     = 14
}

variable "visibility_timeout_seconds" {
  description = "Visibility timeout for the main queue in seconds"
  type        = number
  default     = 60
}

variable "max_receive_count" {
  description = "Maximum receives before a message is redriven to the DLQ"
  type        = number
  default     = 3
}

variable "alert_topic_name" {
  description = "Name of the SNS topic used for partner integration alarms"
  type        = string
  default     = "partner-integration-alerts"
}

variable "alert_email" {
  description = "Optional email address subscribed to the alarm SNS topic (leave empty to wire an existing paging system)"
  type        = string
  default     = ""
}

variable "log_group_name" {
  description = "CloudWatch log group receiving the application structured logs (event=integration_timeout / event=integration_submit_failed)"
  type        = string
  default     = "/aws/application/insurance-management-system"
}
