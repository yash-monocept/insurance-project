import http from "k6/http";
import { check, sleep } from "k6";
import { Rate, Trend } from "k6/metrics";

/**
 * Partner-integration load profile (M12).
 *
 * Exercises the user-facing async contract end to end:
 *   1. sign in as an admin to obtain a JWT
 *   2. POST /api/integration/claim-surveys with a fresh CLAIM.SURVEY.REQUEST
 *   3. poll GET /api/integration/requests/{correlationId} with exponential
 *      backoff until a terminal status or POLLS is reached
 *
 * Point BASE_URL at a locally running backend with the integration flag on
 * and WireMock (or a real partner) serving POST /api/claim-surveys with 202.
 * See loadtest/README.md for setup and environment variables.
 */

const BASE_URL = (__ENV.BASE_URL || "http://localhost:8080").replace(/\/+$/, "");
const ADMIN_IDENTIFIER = __ENV.ADMIN_IDENTIFIER || "admin@insurance.com";
const ADMIN_PASSWORD = __ENV.ADMIN_PASSWORD || "Admin@123";
const PARTNER = (__ENV.PARTNER || "XBANK").toUpperCase();
const POLLS = Number(__ENV.POLLS || 3);
const POLL_BASE_MS = Number(__ENV.POLL_BASE_MS || 250);
const POLL_MAX_MS = Number(__ENV.POLL_MAX_MS || 4000);
const TERMINAL_STATUSES = ["COMPLETED", "FAILED", "TIMED_OUT"];

const submitDuration = new Trend("integration_submit_duration", true);
const statusDuration = new Trend("integration_status_duration", true);
const submitErrorRate = new Rate("integration_submit_error_rate");

export const options = {
  scenarios: {
    submit_and_poll: {
      executor: "ramping-vus",
      startVUs: 0,
      stages: [
        { duration: __ENV.RAMP_UP || "10s", target: Number(__ENV.VUS || 5) },
        { duration: __ENV.DURATION || "30s", target: Number(__ENV.VUS || 5) },
        { duration: "5s", target: 0 },
      ],
      gracefulRampDown: "5s",
    },
  },
  thresholds: {
    http_req_failed: ["rate<0.01"],
    "http_req_duration{endpoint:submit}": ["p(95)<2000"],
    "http_req_duration{endpoint:status}": ["p(95)<500"],
    checks: ["rate>0.99"],
    integration_submit_error_rate: ["rate<0.01"],
  },
};

function uuidv4() {
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === "x" ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

function authHeaders(token) {
  return {
    Authorization: `Bearer ${token}`,
    "Content-Type": "application/json",
  };
}

function buildEnvelope(adminId) {
  return {
    header: {
      messageId: uuidv4(),
      correlationId: uuidv4(),
      causationId: null,
      messageType: "CLAIM.SURVEY.REQUEST",
      schemaVersion: "1.0",
      timestamp: new Date().toISOString(),
      source: "INSURANCE_MS",
      target: PARTNER,
      idempotencyKey: `survey-load:${__VU}:${__ITER}:${uuidv4()}`,
    },
    request: {
      metadata: {
        source: "CUSTOMER_PORTAL",
        company: PARTNER,
        actor: { type: "USER", id: String(adminId), role: "ADMIN" },
      },
      payload: {
        claimNumber: "CLM-LOAD-000123",
        policyNumber: "POL-LOAD-000456",
        incidentDate: "2026-12-01",
        surveyType: "MOTOR_DAMAGE_ASSESSMENT",
        vehicle: {
          registrationNumber: "KA01AB1234",
          make: "Maruti",
          model: "Swift",
          manufactureYear: 2022,
        },
        incidentLocation: { city: "Bengaluru", state: "KA" },
        claimAmount: { amount: "85000.00", currency: "INR" },
        contact: {
          name: "Load Test User",
          mobile: "9876543210",
          email: "loadtest@example.com",
        },
      },
    },
  };
}

export function setup() {
  const response = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ identifier: ADMIN_IDENTIFIER, password: ADMIN_PASSWORD }),
    { headers: { "Content-Type": "application/json" }, tags: { endpoint: "login" } },
  );

  const ok = check(response, {
    "login returns 200": (r) => r.status === 200,
    "login returns a token": (r) => {
      try {
        return Boolean(r.json("data.token"));
      } catch (_) {
        return false;
      }
    },
  });
  if (!ok) {
    throw new Error(
      `Load-test setup failed: POST /api/auth/login returned ${response.status}`,
    );
  }

  const body = response.json();
  return { token: body.data.token, adminId: body.data.id };
}

export default function (data) {
  const envelope = buildEnvelope(data.adminId);
  const correlationId = envelope.header.correlationId;

  const submit = http.post(
    `${BASE_URL}/api/integration/claim-surveys`,
    JSON.stringify(envelope),
    {
      headers: authHeaders(data.token),
      tags: { endpoint: "submit" },
    },
  );
  submitDuration.add(submit.timings.duration);

  let submitted = false;
  try {
    submitted = submit.status === 202 && submit.json("success") === true;
  } catch (_) {
    submitted = false;
  }
  submitErrorRate.add(!submitted);

  check(submit, {
    "submit returns 202": (r) => r.status === 202,
    "submit returns success envelope": (r) => {
      try {
        return r.json("success") === true;
      } catch (_) {
        return false;
      }
    },
    "submit returns correlationId": (r) => {
      try {
        return r.json("data.correlationId") === correlationId;
      } catch (_) {
        return false;
      }
    },
  });

  if (!submitted) {
    return;
  }

  let delayMs = POLL_BASE_MS;
  for (let poll = 0; poll < POLLS; poll += 1) {
    sleep(delayMs / 1000);

    const statusResponse = http.get(
      `${BASE_URL}/api/integration/requests/${correlationId}`,
      {
        headers: authHeaders(data.token),
        tags: { endpoint: "status" },
      },
    );
    statusDuration.add(statusResponse.timings.duration);

    check(statusResponse, {
      "status poll returns 200": (r) => r.status === 200,
      "status poll returns a known status": (r) => {
        try {
          return typeof r.json("data.status") === "string";
        } catch (_) {
          return false;
        }
      },
    });

    let current = "";
    try {
      current = statusResponse.json("data.status") || "";
    } catch (_) {
      current = "";
    }
    if (TERMINAL_STATUSES.indexOf(current) !== -1) {
      break;
    }
    delayMs = Math.min(POLL_MAX_MS, delayMs * 2);
  }
}
