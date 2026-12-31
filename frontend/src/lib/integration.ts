import type {
  Claim,
  ClaimSurveyEnvelope,
  ClaimSurveyPayload,
  IntegrationStatus,
} from "@/types"

/** Statuses after which the UI stops polling and the request awaits a new action. */
export const INTEGRATION_TERMINAL_STATUSES: readonly IntegrationStatus[] = [
  "COMPLETED",
  "FAILED",
  "TIMED_OUT",
  "DEAD_LETTERED",
]

export function isTerminalIntegrationStatus(status?: string | null): boolean {
  return !!status && (INTEGRATION_TERMINAL_STATUSES as readonly string[]).includes(status)
}

export function isFailureIntegrationStatus(status?: string | null): boolean {
  return status === "FAILED" || status === "TIMED_OUT" || status === "DEAD_LETTERED"
}

/** Human readable label for a contract status (e.g. AWAITING_CALLBACK -> "Awaiting callback"). */
export function formatIntegrationStatus(status?: string | null): string {
  if (!status) return "Unknown"
  const label = status.replace(/_/g, " ").toLowerCase()
  return label.charAt(0).toUpperCase() + label.slice(1)
}

/** RFC 4122 v4 id, with a fallback for environments without crypto.randomUUID. */
export function newUuid(): string {
  const cryptoObj = typeof globalThis !== "undefined" ? (globalThis.crypto as Crypto | undefined) : undefined
  if (cryptoObj && typeof cryptoObj.randomUUID === "function") {
    return cryptoObj.randomUUID()
  }
  const bytes = new Uint8Array(16)
  if (cryptoObj && typeof cryptoObj.getRandomValues === "function") {
    cryptoObj.getRandomValues(bytes)
  } else {
    for (let i = 0; i < bytes.length; i += 1) bytes[i] = Math.floor(Math.random() * 256)
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("")
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

export function portalSourceForRole(
  role?: string | null,
): "CUSTOMER_PORTAL" | "AGENT_PORTAL" | "ADMIN_PORTAL" {
  if (role === "ADMIN") return "ADMIN_PORTAL"
  if (role === "AGENT") return "AGENT_PORTAL"
  return "CUSTOMER_PORTAL"
}

export interface ClaimSurveyFormInput {
  surveyType: ClaimSurveyPayload["surveyType"]
  registrationNumber: string
  make: string
  model: string
  manufactureYear?: string | number | null
  city: string
  state?: string
  contactName?: string
  contactMobile?: string
  contactEmail?: string
}

export interface BuildClaimSurveyEnvelopeInput {
  user: { id?: number | string | null; email?: string | null; role?: string | null }
  claim: Pick<Claim, "claimNumber" | "policyNumber" | "incidentDate" | "claimAmount" | "customerName">
  form: ClaimSurveyFormInput
  /** Partner/tenant code; defaults to the shipped X Bank partner. */
  partnerCode?: string
  /** Override the generated correlation id (used by tests/callers resuming a draft). */
  correlationId?: string
  /** Override the generated idempotency key. */
  idempotencyKey?: string
  /** Override "now" for deterministic tests. */
  now?: Date
}

function optionalText(value?: string | null): string | undefined {
  const trimmed = value?.trim()
  return trimmed ? trimmed : undefined
}

/**
 * Builds a `CLAIM.SURVEY.REQUEST` envelope that satisfies the v1 contract
 * schemas. Throws an Error with a user-facing message when the signed-in user
 * has no persisted id (needed for the actor assertion).
 */
export function buildClaimSurveyEnvelope({
  user,
  claim,
  form,
  partnerCode = "XBANK",
  correlationId,
  idempotencyKey,
  now = new Date(),
}: BuildClaimSurveyEnvelopeInput): ClaimSurveyEnvelope {
  if (user.id === undefined || user.id === null || `${user.id}`.trim() === "") {
    throw new Error("Your session is missing the user id required to submit a survey request. Please sign in again.")
  }
  const role = (user.role || "CUSTOMER").toUpperCase()
  const actorId = String(user.id)

  const manufactureYearText = optionalText(
    form.manufactureYear === undefined || form.manufactureYear === null ? undefined : String(form.manufactureYear),
  )
  const manufactureYear = manufactureYearText === undefined ? undefined : Number(manufactureYearText)
  if (
    manufactureYearText !== undefined &&
    (!Number.isInteger(manufactureYear) || manufactureYear! < 1900 || manufactureYear! > 2100)
  ) {
    throw new Error("Manufacture year must be a whole number between 1900 and 2026.")
  }

  const contactName = optionalText(form.contactName) ?? optionalText(claim.customerName)
  const contactMobile = optionalText(form.contactMobile)
  const contactEmail = optionalText(form.contactEmail) ?? optionalText(user.email)
  const contact: ClaimSurveyPayload["contact"] = {}
  if (contactName) contact.name = contactName
  if (contactMobile) contact.mobile = contactMobile
  if (contactEmail) contact.email = contactEmail

  const state = optionalText(form.state)
  const payload: ClaimSurveyPayload = {
    claimNumber: claim.claimNumber,
    policyNumber: claim.policyNumber,
    incidentDate: claim.incidentDate,
    surveyType: form.surveyType,
    vehicle: {
      registrationNumber: form.registrationNumber.trim().toUpperCase(),
      make: form.make.trim(),
      model: form.model.trim(),
      ...(manufactureYear !== undefined ? { manufactureYear } : {}),
    },
    ...(form.city.trim() ? { incidentLocation: { city: form.city.trim(), ...(state ? { state } : {}) } } : {}),
    claimAmount: {
      amount: (Number.isFinite(Number(claim.claimAmount)) ? Number(claim.claimAmount) : 0).toFixed(2),
      currency: "INR",
    },
    ...(Object.keys(contact).length > 0 ? { contact } : {}),
  }

  const id = correlationId ?? newUuid()
  return {
    header: {
      messageId: newUuid(),
      correlationId: id,
      causationId: null,
      messageType: "CLAIM.SURVEY.REQUEST",
      schemaVersion: "1.0",
      timestamp: now.toISOString(),
      source: "INSURANCE_MS",
      target: partnerCode.toUpperCase(),
      idempotencyKey: idempotencyKey ?? `survey-req:${claim.claimNumber}:${newUuid()}`,
    },
    request: {
      metadata: {
        source: portalSourceForRole(role),
        company: partnerCode.toUpperCase(),
        actor: { type: "USER", id: actorId, role },
      },
      payload,
    },
  }
}

/**
 * Extracts the most useful message from an axios/contract error. Handles the
 * integration error body (`{ error: { code, message } }`) as well as the
 * standard `GlobalExceptionHandler` body (`{ message }`).
 */
export function extractApiErrorMessage(error: any, fallback = "Something went wrong. Please try again."): string {
  const data = error?.response?.data
  const contractError = data?.error
  if (contractError && typeof contractError === "object") {
    const code = typeof contractError.code === "string" ? contractError.code : undefined
    const message = typeof contractError.message === "string" ? contractError.message : undefined
    if (code && message) return `${code}: ${message}`
    if (message) return message
    if (code) return code
  }
  if (typeof data?.message === "string" && data.message.trim()) return data.message
  if (typeof error?.message === "string" && error.message.trim()) return error.message
  return fallback
}
