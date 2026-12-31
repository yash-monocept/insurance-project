import { describe, expect, it } from "vitest"
import {
  buildClaimSurveyEnvelope,
  extractApiErrorMessage,
  formatIntegrationStatus,
  isFailureIntegrationStatus,
  isTerminalIntegrationStatus,
  newUuid,
  portalSourceForRole,
} from "./integration"

const uuidPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i

const claim = {
  claimNumber: "CLM-2026-000123",
  policyNumber: "POL-2026-000456",
  incidentDate: "2026-12-01",
  claimAmount: 85000,
  customerName: "Asha Rao",
}

const form = {
  surveyType: "MOTOR_DAMAGE_ASSESSMENT" as const,
  registrationNumber: "ka01ab1234",
  make: " Maruti ",
  model: "Swift",
  manufactureYear: "2022",
  city: " Bengaluru ",
  state: "KA",
  contactMobile: "9876543210",
  contactEmail: "asha@example.com",
}

describe("integration helpers", () => {
  it("classifies terminal and failure statuses", () => {
    expect(isTerminalIntegrationStatus("COMPLETED")).toBe(true)
    expect(isTerminalIntegrationStatus("FAILED")).toBe(true)
    expect(isTerminalIntegrationStatus("TIMED_OUT")).toBe(true)
    expect(isTerminalIntegrationStatus("DEAD_LETTERED")).toBe(true)
    expect(isTerminalIntegrationStatus("AWAITING_CALLBACK")).toBe(false)
    expect(isTerminalIntegrationStatus("SUBMITTED")).toBe(false)
    expect(isTerminalIntegrationStatus(null)).toBe(false)
    expect(isTerminalIntegrationStatus(undefined)).toBe(false)

    expect(isFailureIntegrationStatus("FAILED")).toBe(true)
    expect(isFailureIntegrationStatus("TIMED_OUT")).toBe(true)
    expect(isFailureIntegrationStatus("DEAD_LETTERED")).toBe(true)
    expect(isFailureIntegrationStatus("COMPLETED")).toBe(false)
    expect(isFailureIntegrationStatus("AWAITING_CALLBACK")).toBe(false)
  })

  it("formats contract statuses for display", () => {
    expect(formatIntegrationStatus("AWAITING_CALLBACK")).toBe("Awaiting callback")
    expect(formatIntegrationStatus("COMPLETED")).toBe("Completed")
    expect(formatIntegrationStatus(null)).toBe("Unknown")
  })

  it("maps roles to portal metadata sources", () => {
    expect(portalSourceForRole("ADMIN")).toBe("ADMIN_PORTAL")
    expect(portalSourceForRole("AGENT")).toBe("AGENT_PORTAL")
    expect(portalSourceForRole("CUSTOMER")).toBe("CUSTOMER_PORTAL")
    expect(portalSourceForRole(undefined)).toBe("CUSTOMER_PORTAL")
  })

  it("generates RFC 4122 v4 ids", () => {
    const first = newUuid()
    const second = newUuid()
    expect(first).toMatch(uuidPattern)
    expect(second).toMatch(uuidPattern)
    expect(first).not.toBe(second)
  })
})

describe("buildClaimSurveyEnvelope", () => {
  const now = new Date("2026-12-31T10:15:30.000Z")

  it("builds a schema-shaped CLAIM.SURVEY.REQUEST envelope", () => {
    const envelope = buildClaimSurveyEnvelope({
      user: { id: 42, email: "asha@example.com", role: "CUSTOMER" },
      claim,
      form,
      now,
    })

    expect(envelope.header.messageType).toBe("CLAIM.SURVEY.REQUEST")
    expect(envelope.header.schemaVersion).toBe("1.0")
    expect(envelope.header.source).toBe("INSURANCE_MS")
    expect(envelope.header.target).toBe("XBANK")
    expect(envelope.header.causationId).toBeNull()
    expect(envelope.header.messageId).toMatch(uuidPattern)
    expect(envelope.header.correlationId).toMatch(uuidPattern)
    expect(envelope.header.timestamp).toBe("2026-12-31T10:15:30.000Z")
    expect(envelope.header.idempotencyKey).toMatch(/^survey-req:CLM-2026-000123:/)
    expect(envelope.header.idempotencyKey).toMatch(/^[A-Za-z0-9._:-]+$/)

    expect(envelope.request.metadata).toEqual({
      source: "CUSTOMER_PORTAL",
      company: "XBANK",
      actor: { type: "USER", id: "42", role: "CUSTOMER" },
    })
    expect(envelope.request.payload).toEqual({
      claimNumber: "CLM-2026-000123",
      policyNumber: "POL-2026-000456",
      incidentDate: "2026-12-01",
      surveyType: "MOTOR_DAMAGE_ASSESSMENT",
      vehicle: { registrationNumber: "KA01AB1234", make: "Maruti", model: "Swift", manufactureYear: 2022 },
      incidentLocation: { city: "Bengaluru", state: "KA" },
      claimAmount: { amount: "85000.00", currency: "INR" },
      contact: { name: "Asha Rao", mobile: "9876543210", email: "asha@example.com" },
    })
  })

  it("honours explicit id overrides and role-specific portal source", () => {
    const envelope = buildClaimSurveyEnvelope({
      user: { id: 7, role: "ADMIN" },
      claim,
      form: {
        ...form,
        manufactureYear: "",
        state: "",
        contactMobile: "",
      },
      correlationId: "11111111-1111-4111-8111-111111111111",
      idempotencyKey: "survey-req:custom-key",
      now,
    })

    expect(envelope.header.correlationId).toBe("11111111-1111-4111-8111-111111111111")
    expect(envelope.header.idempotencyKey).toBe("survey-req:custom-key")
    expect(envelope.request.metadata.source).toBe("ADMIN_PORTAL")
    expect(envelope.request.metadata.actor).toEqual({ type: "USER", id: "7", role: "ADMIN" })
    expect(envelope.request.payload.vehicle).not.toHaveProperty("manufactureYear")
    expect(envelope.request.payload.incidentLocation).toEqual({ city: "Bengaluru" })
    expect(envelope.request.payload.contact).toEqual({ name: "Asha Rao", email: "asha@example.com" })
  })

  it("rejects a session without a user id", () => {
    expect(() =>
      buildClaimSurveyEnvelope({ user: { role: "CUSTOMER" }, claim, form, now }),
    ).toThrow(/user id required/i)
  })

  it("rejects an invalid manufacture year", () => {
    expect(() =>
      buildClaimSurveyEnvelope({ user: { id: 1 }, claim, form: { ...form, manufactureYear: "1200" }, now }),
    ).toThrow(/manufacture year/i)
  })
})

describe("extractApiErrorMessage", () => {
  it("formats contract error bodies with their code", () => {
    expect(
      extractApiErrorMessage({
        response: { status: 503, data: { success: false, error: { code: "PARTNER_UNAVAILABLE", message: "Down" } } },
      }),
    ).toBe("PARTNER_UNAVAILABLE: Down")
  })

  it("falls back to standard error messages and then the default", () => {
    expect(extractApiErrorMessage({ response: { data: { message: "Bad request" } } })).toBe("Bad request")
    expect(extractApiErrorMessage({ message: "Network Error" })).toBe("Network Error")
    expect(extractApiErrorMessage(undefined, "Fallback")).toBe("Fallback")
  })
})
