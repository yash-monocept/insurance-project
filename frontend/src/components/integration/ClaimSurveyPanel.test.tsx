import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { act, fireEvent, screen } from "@testing-library/react"
import ClaimSurveyPanel from "./ClaimSurveyPanel"
import * as api from "@/services/api"
import { useAuth } from "@/context/AuthContext"
import { apiResponse, renderWithProviders } from "@/test/utils"
import type { Claim, IntegrationRequestStatus, IntegrationStatus } from "@/types"

vi.mock("@/services/api", () => ({
  submitClaimSurvey: vi.fn(),
  getIntegrationRequestStatus: vi.fn(),
}))
vi.mock("@/context/AuthContext", () => ({ useAuth: vi.fn() }))
vi.mock("sonner", () => ({ toast: Object.assign(vi.fn(), { error: vi.fn() }) }))

const mockedApi = vi.mocked(api)

const claim: Claim = {
  id: 7,
  claimNumber: "CLM-2026-000123",
  policyNumber: "POL-2026-000456",
  customerName: "Asha Rao",
  claimAmount: 85000,
  claimReason: "Accident",
  incidentDate: "2026-12-01",
  claimStatus: "SUBMITTED",
  createdDate: "2026-12-01T10:00:00Z",
  updatedDate: "2026-12-01T10:00:00Z",
}

const baseTimeline = [
  { changedAt: "2026-12-31T10:00:00Z", previousStatus: null, newStatus: "RECEIVED", reason: "Request created" },
  { changedAt: "2026-12-31T10:00:01Z", previousStatus: "RECEIVED", newStatus: "VALIDATED", reason: "Envelope validated" },
  { changedAt: "2026-12-31T10:00:02Z", previousStatus: "VALIDATED", newStatus: "SUBMITTED", reason: "Calling partner" },
  {
    changedAt: "2026-12-31T10:00:03Z",
    previousStatus: "SUBMITTED",
    newStatus: "AWAITING_CALLBACK",
    reason: "Partner accepted request",
  },
] as IntegrationRequestStatus["timeline"]

function statusView(
  status: IntegrationStatus,
  overrides: Partial<IntegrationRequestStatus> = {},
): IntegrationRequestStatus {
  return {
    correlationId: "corr-123",
    partnerCode: "XBANK",
    messageType: "CLAIM.SURVEY.REQUEST",
    status,
    partnerReference: "XB-REF-1",
    failureCode: null,
    failureMessage: null,
    createdAt: "2026-12-31T10:00:00Z",
    updatedAt: "2026-12-31T10:00:00Z",
    completedAt: null,
    timeline: baseTimeline,
    ...overrides,
  }
}

async function flush(times = 5) {
  await act(async () => {
    for (let i = 0; i < times; i += 1) await Promise.resolve()
  })
}

function fillValidForm() {
  fireEvent.change(screen.getByLabelText("Registration number"), { target: { value: "ka01ab1234" } })
  fireEvent.change(screen.getByLabelText("Vehicle make"), { target: { value: "Maruti" } })
  fireEvent.change(screen.getByLabelText("Vehicle model"), { target: { value: "Swift" } })
  fireEvent.change(screen.getByLabelText("Incident city"), { target: { value: "Bengaluru" } })
}

describe("ClaimSurveyPanel (M10)", () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
    vi.mocked(useAuth).mockReturnValue({
      user: { id: 42, role: "CUSTOMER", email: "asha@example.com" },
    } as any)
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it("submits an envelope, shows pending state, polls with backoff and renders the completed timeline", async () => {
    mockedApi.submitClaimSurvey.mockResolvedValue(
      apiResponse({
        correlationId: "corr-123",
        status: "AWAITING_CALLBACK",
        partnerReference: "XB-REF-1",
      }),
    )
    mockedApi.getIntegrationRequestStatus
      .mockResolvedValueOnce(apiResponse(statusView("AWAITING_CALLBACK")))
      .mockResolvedValueOnce(
        apiResponse(
          statusView("COMPLETED", {
            completedAt: "2026-12-31T10:05:00Z",
            timeline: [
              ...baseTimeline,
              {
                changedAt: "2026-12-31T10:04:00Z",
                previousStatus: "AWAITING_CALLBACK",
                newStatus: "COMPLETED",
                reason: "Survey result applied",
              },
            ],
          }),
        ),
      )

    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fillValidForm()
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))
    await flush()

    expect(mockedApi.submitClaimSurvey).toHaveBeenCalledTimes(1)
    const envelope = mockedApi.submitClaimSurvey.mock.calls[0][0]
    expect(envelope.header.messageType).toBe("CLAIM.SURVEY.REQUEST")
    expect(envelope.header.schemaVersion).toBe("1.0")
    expect(envelope.header.source).toBe("INSURANCE_MS")
    expect(envelope.header.target).toBe("XBANK")
    expect(envelope.header.idempotencyKey).toMatch(/^survey-req:CLM-2026-000123:/)
    expect(envelope.request.metadata).toEqual({
      source: "CUSTOMER_PORTAL",
      company: "XBANK",
      actor: { type: "USER", id: "42", role: "CUSTOMER" },
    })
    expect(envelope.request.payload).toMatchObject({
      claimNumber: "CLM-2026-000123",
      policyNumber: "POL-2026-000456",
      incidentDate: "2026-12-01",
      surveyType: "MOTOR_DAMAGE_ASSESSMENT",
      vehicle: { registrationNumber: "KA01AB1234", make: "Maruti", model: "Swift" },
      incidentLocation: { city: "Bengaluru" },
      claimAmount: { amount: "85000.00", currency: "INR" },
    })

    expect(screen.getByTestId("integration-correlation-id")).toHaveTextContent("corr-123")
    expect(screen.getByTestId("integration-current-status")).toHaveTextContent("Awaiting callback")
    expect(screen.getByTestId("integration-polling")).toBeInTheDocument()
    expect(screen.getAllByTestId("integration-timeline-entry")).toHaveLength(4)
    expect(screen.getByText("Partner accepted request")).toBeInTheDocument()
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledWith("corr-123")
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(1)

    // No poll before the initial 1000ms backoff elapses.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(999)
    })
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(1)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    await flush()

    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(2)
    expect(screen.getByTestId("integration-current-status")).toHaveTextContent("Completed")
    expect(screen.getByTestId("integration-completed")).toBeInTheDocument()
    expect(screen.queryByTestId("integration-polling")).not.toBeInTheDocument()
    expect(screen.getByText("Survey result applied")).toBeInTheDocument()
    expect(screen.getAllByTestId("integration-timeline-entry")).toHaveLength(5)

    // Terminal states stop polling.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(30000)
    })
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(2)
  })

  it("validates required fields before calling the API", async () => {
    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))

    expect(screen.getByTestId("survey-form-error")).toHaveTextContent(
      "Vehicle registration number is required.",
    )
    expect(mockedApi.submitClaimSurvey).not.toHaveBeenCalled()
  })

  it("rejects an invalid mobile number in the form", async () => {
    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fillValidForm()
    fireEvent.change(screen.getByLabelText("Contact mobile (optional)"), { target: { value: "abc" } })
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))

    expect(screen.getByTestId("survey-form-error")).toHaveTextContent(/Contact mobile/)
    expect(mockedApi.submitClaimSurvey).not.toHaveBeenCalled()
  })

  it("shows a submission error state and retries with a fresh envelope", async () => {
    mockedApi.submitClaimSurvey
      .mockRejectedValueOnce({
        response: {
          status: 503,
          data: { success: false, error: { code: "PARTNER_UNAVAILABLE", message: "Partner is down" } },
        },
      })
      .mockResolvedValueOnce(
        apiResponse({
          correlationId: "corr-retry",
          status: "AWAITING_CALLBACK",
          partnerReference: "XB-RETRY",
        }),
      )
    mockedApi.getIntegrationRequestStatus.mockResolvedValue(
      apiResponse(statusView("AWAITING_CALLBACK", { correlationId: "corr-retry" })),
    )

    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fillValidForm()
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))
    await flush()

    expect(screen.getByTestId("survey-submit-error")).toHaveTextContent("PARTNER_UNAVAILABLE: Partner is down")
    expect(screen.queryByTestId("integration-status-section")).not.toBeInTheDocument()

    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    await flush()

    expect(mockedApi.submitClaimSurvey).toHaveBeenCalledTimes(2)
    const first = mockedApi.submitClaimSurvey.mock.calls[0][0]
    const second = mockedApi.submitClaimSurvey.mock.calls[1][0]
    expect(second.header.correlationId).not.toBe(first.header.correlationId)
    expect(second.header.idempotencyKey).not.toBe(first.header.idempotencyKey)
    expect(screen.queryByTestId("survey-submit-error")).not.toBeInTheDocument()
    expect(screen.getByTestId("integration-correlation-id")).toHaveTextContent("corr-retry")
  })

  it("shows failure code, message and the timeline for a failed request", async () => {
    mockedApi.submitClaimSurvey.mockResolvedValue(
      apiResponse({ correlationId: "corr-123", status: "AWAITING_CALLBACK", partnerReference: "XB-REF-1" }),
    )
    mockedApi.getIntegrationRequestStatus.mockResolvedValue(
      apiResponse(
        statusView("FAILED", {
          failureCode: "PARTNER_UNAVAILABLE",
          failureMessage: "Partner rejected the claim survey",
          timeline: [
            ...baseTimeline,
            {
              changedAt: "2026-12-31T10:03:00Z",
              previousStatus: "SUBMITTED",
              newStatus: "FAILED",
              reason: "Partner rejected the claim survey",
            },
          ],
        }),
      ),
    )

    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fillValidForm()
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))
    await flush()

    const failure = screen.getByTestId("integration-failure")
    expect(failure).toHaveTextContent("PARTNER_UNAVAILABLE")
    expect(failure).toHaveTextContent("Partner rejected the claim survey")
    expect(screen.getByTestId("integration-current-status")).toHaveTextContent("Failed")
    expect(screen.queryByTestId("integration-polling")).not.toBeInTheDocument()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(60000)
    })
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(1)
  })

  it("shows a status polling error and retries when asked", async () => {
    mockedApi.submitClaimSurvey.mockResolvedValue(
      apiResponse({ correlationId: "corr-123", status: "AWAITING_CALLBACK", partnerReference: "XB-REF-1" }),
    )
    mockedApi.getIntegrationRequestStatus
      .mockRejectedValueOnce({
        response: { status: 403, data: { success: false, error: { code: "IDENTITY_MISMATCH", message: "Not allowed" } } },
      })
      .mockResolvedValueOnce(apiResponse(statusView("COMPLETED")))

    renderWithProviders(<ClaimSurveyPanel claim={claim} />)
    fillValidForm()
    fireEvent.click(screen.getByRole("button", { name: /Submit survey request/i }))
    await flush()

    const statusError = screen.getByTestId("integration-status-error")
    expect(statusError).toHaveTextContent("IDENTITY_MISMATCH: Not allowed")
    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(1)

    fireEvent.click(screen.getByRole("button", { name: /Retry status check/i }))
    await flush()

    expect(mockedApi.getIntegrationRequestStatus).toHaveBeenCalledTimes(2)
    expect(screen.queryByTestId("integration-status-error")).not.toBeInTheDocument()
    expect(screen.getByTestId("integration-completed")).toBeInTheDocument()
    expect(screen.getByTestId("integration-current-status")).toHaveTextContent("Completed")
  })
})
