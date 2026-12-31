# Partner Callback Queue — Local Development (ElasticMQ)

This directory provides a local stand-in for AWS SQS using [ElasticMQ](https://elasticmq.org/),
so the partner callback flow can be developed and tested without an AWS account.

## What is provided

- **Docker Compose** (`docker-compose.yml`) — runs ElasticMQ on port 9324 with the
  SQS-compatible API.
- **ElasticMQ configuration** (`elasticmq.conf`) — defines the `partner-callbacks`
  queue, the `partner-callbacks-dlq` dead-letter queue, and the redrive policy
  (`maxReceiveCount = 3`).
- **Queue names** match the production topology in [`../terraform/`](../terraform/).

## Prerequisites

- Docker and Docker Compose
- No AWS credentials are required; ElasticMQ never calls AWS.

## Start the local queue

```bash
cd infra/local
docker compose up -d
```

ElasticMQ listens on `http://localhost:9324`. The SQS-compatible endpoint is
`http://localhost:9324`.

## Queues created on startup

| Queue | Purpose | Retention | Max receive count |
|-------|---------|-----------|-------------------|
| `partner-callbacks` | Partner result callbacks | 4 days | 3 (then redrive to DLQ) |
| `partner-callbacks-dlq` | Dead-letter queue for failed callbacks | 14 days | — |

## Connect the backend

Point the application at ElasticMQ by setting the SQS endpoint override. ElasticMQ
is SQS-compatible so the AWS SDK v2 can use it directly with the URL-connection
client:

```
AWS_ENDPOINT_URL=http://localhost:9324
AWS_ACCESS_KEY_ID=x
AWS_SECRET_ACCESS_KEY=x
AWS_REGION=us-east-1
```

(The access key/secret are arbitrary; ElasticMQ does not validate them.)

The partner integration feature flag remains off by default
(`app.integration.enabled=false`). Enable it only when testing the callback flow
locally:

```
app.integration.enabled=true
```

## Stop

```bash
docker compose down
```

## Notes

- ElasticMQ is a single-node, in-memory SQS implementation. Queue state is lost
  when the container is removed unless persistence is configured.
- This is a development aid only; production uses AWS SQS (see
  [`../terraform/`](../terraform/)).
- The Lambda callback bridge (M8) polls this same queue locally using the
  ElasticMQ endpoint.
