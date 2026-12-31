#!/bin/bash
# LocalStack bootstrap: creates the SQS queue and Lambda function for the callback bridge.
set -e

QUEUE_URL=$(awslocal sqs create-queue \
    --queue-name partner-callbacks \
    --attributes '{"VisibilityTimeout":"60","MessageRetentionPeriod":"345600"}' \
    --output text --query QueueUrl)

DLQ_URL=$(awslocal sqs create-queue \
    --queue-name partner-callbacks-dlq \
    --attributes '{"VisibilityTimeout":"60","MessageRetentionPeriod":"1209600"}' \
    --output text --query QueueUrl)

# Set redrive policy on main queue
awslocal sqs set-queue-attributes \
    --queue-url "$QUEUE_URL" \
    --attributes "{\"RedrivePolicy\":\"{\\\"deadLetterTargetArn\\\":\\\"$DLQ_URL\\\",\\\"maxReceiveCount\\\":3}\",\"MessageRetentionPeriod\":\"345600\",\"VisibilityTimeout\":\"60\"}"

echo "Created SQS queue: $QUEUE_URL"
echo "Created DLQ: $DLQ_URL"
