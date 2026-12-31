# Dead-letter queue for failed partner callback messages.
resource "aws_sqs_queue" "dlq" {
  name                      = var.dlq_name
  retention_period_seconds  = var.dlq_retention_days * 86400
  visibility_timeout_seconds = var.visibility_timeout_seconds

  tags = {
    Name        = var.dlq_name
    Environment = "partner-integration"
  }
}

# Main callback queue with redrive policy to the DLQ.
resource "aws_sqs_queue" "callbacks" {
  name                      = var.queue_name
  retention_period_seconds  = var.main_queue_retention_days * 86400
  visibility_timeout_seconds = var.visibility_timeout_seconds

  redrive_policy {
    dead_letter_target_arn = aws_sqs_queue.dlq.arn
    max_receive_count      = var.max_receive_count
  }

  tags = {
    Name        = var.queue_name
    Environment = "partner-integration"
  }
}

# Queue policy: only the partner's AWS principal can SendMessage.
# The Lambda execution role (provisioned separately in M8) receives
# ReceiveMessage/DeleteMessage/GetQueueAttributes via IAM policy attachment.
resource "aws_sqs_queue_policy" "callback_queue_policy" {
  queue_url = aws_sqs_queue.callbacks.id

  policy = data.aws_iam_policy_document.callback_queue_policy.json
}

data "aws_iam_policy_document" "callback_queue_policy" {
  statement {
    sid       = "AllowPartnerSendMessage"
    effect    = "Allow"
    principals {
      type        = "AWS"
      identifiers = ["arn:aws:iam::${var.partner_aws_account_id}:root"]
    }
    actions   = ["sqs:SendMessage"]
    resources = [aws_sqs_queue.callbacks.arn]

    condition {
      test     = "ArnEquals"
      variable = "aws:SourceArn"
      values   = [aws_sqs_queue.callbacks.arn]
    }
  }
}
