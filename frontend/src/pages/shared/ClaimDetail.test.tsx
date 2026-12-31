import { beforeEach, describe, expect, it, vi } from "vitest"
import { screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import ClaimDetail from "./ClaimDetail"
import * as api from "@/services/api"
import { useAuth } from "@/context/AuthContext"
import { apiResponse, page, renderWithProviders } from "@/test/utils"

vi.mock("@/services/api", () => ({
  getClaimById: vi.fn(),
  getClaimHistory: vi.fn(),
  getClaimDocuments: vi.fn(),
  reviewClaim: vi.fn(),
  recommendClaim: vi.fn(),
  decideClaim: vi.fn(),
  submitClaimSurvey: vi.fn(),
  getIntegrationRequestStatus: vi.fn(),
}))
vi.mock("@/context/AuthContext", () => ({ useAuth: vi.fn() }))
vi.mock("sonner", () => ({ toast: Object.assign(vi.fn(), { error: vi.fn() }) }))

const mockedApi = vi.mocked(api)

function setup(role: "ADMIN" | "AGENT" | "CUSTOMER", claimStatus: string) {
  vi.mocked(useAuth).mockReturnValue({ user: { role } } as any)
  mockedApi.getClaimById.mockResolvedValue(apiResponse({
    id: 7, claimNumber: "CLM-7", policyNumber: "POL-1", customerName: "Alice",
    claimAmount: 2500, claimReason: "Hospitalisation", incidentDate: "2026-11-01", claimStatus,
  }))
  mockedApi.getClaimHistory.mockResolvedValue(apiResponse(page([
    { id: 1, previousStatus: null, newStatus: "SUBMITTED", remarks: "Claim submitted", updatedBy: "alice@example.com", updatedDate: "2026-11-01" },
  ])))
  mockedApi.getClaimDocuments.mockResolvedValue(apiResponse([
    { id: 1, documentName: "Discharge summary", documentType: "MEDICAL", documentReference: "discharge.pdf", uploadedDate: "2026-11-01" },
  ]))
  for (const fn of [mockedApi.reviewClaim, mockedApi.recommendClaim, mockedApi.decideClaim]) {
    fn.mockResolvedValue(apiResponse({}))
  }
  renderWithProviders(<ClaimDetail />, { path: "/claims/7", routePath: "/claims/:id" })
}

const actionButtons = () =>
  screen.queryAllByRole("button").map((b) => b.textContent?.trim()).filter((t) =>
    /Review|Recommend|Approve|Reject/.test(t ?? ""))

describe("ClaimDetail actions follow the claim lifecycle (SRS 15)", () => {
  beforeEach(() => vi.clearAllMocks())

  it.each([
    ["AGENT", "SUBMITTED", ["Start Review"]],
    ["AGENT", "UNDER_REVIEW", ["Recommend Approval", "Recommend Rejection"]],
    ["AGENT", "RECOMMENDED_FOR_APPROVAL", []],
    ["ADMIN", "SUBMITTED", []],
    ["ADMIN", "UNDER_REVIEW", []],
    ["ADMIN", "RECOMMENDED_FOR_APPROVAL", ["Approve Claim", "Reject Claim"]],
    ["ADMIN", "RECOMMENDED_FOR_REJECTION", ["Approve Claim", "Reject Claim"]],
    ["ADMIN", "APPROVED", []],
    ["ADMIN", "REJECTED", []],
    ["CUSTOMER", "SUBMITTED", []],
    ["CUSTOMER", "RECOMMENDED_FOR_APPROVAL", []],
  ] as const)("%s viewing a %s claim sees %j", async (role, status, expected) => {
    setup(role, status)
    await screen.findByText("CLM-7")
    expect(actionButtons()).toEqual(expected)
  })

  it("shows the status history and supporting documents", async () => {
    setup("CUSTOMER", "SUBMITTED")
    expect(await screen.findByText(/Claim submitted · alice@example.com/)).toBeInTheDocument()
    expect(await screen.findByText("Discharge summary")).toBeInTheDocument()
  })

  it("requires remarks before an action can be recorded", async () => {
    setup("AGENT", "SUBMITTED")
    const button = await screen.findByRole("button", { name: "Start Review" })
    expect(button).toBeDisabled()

    await userEvent.type(screen.getByLabelText("Remarks"), "Checking bills")

    expect(button).toBeEnabled()
  })

  it("sends the agent recommendation with the remarks", async () => {
    setup("AGENT", "UNDER_REVIEW")
    await userEvent.type(await screen.findByLabelText("Remarks"), "Bills verified")
    await userEvent.click(screen.getByRole("button", { name: "Recommend Approval" }))

    await waitFor(() => expect(mockedApi.recommendClaim).toHaveBeenCalledWith(7, {
      recommendedStatus: "RECOMMENDED_FOR_APPROVAL", remarks: "Bills verified",
    }))
  })

  it("sends the admin's final decision", async () => {
    setup("ADMIN", "RECOMMENDED_FOR_REJECTION")
    await userEvent.type(await screen.findByLabelText("Remarks"), "Policy exclusion applies")
    await userEvent.click(screen.getByRole("button", { name: "Reject Claim" }))

    await waitFor(() => expect(mockedApi.decideClaim).toHaveBeenCalledWith(7, {
      finalStatus: "REJECTED", remarks: "Policy exclusion applies",
    }))
  })

  it("shows a not-found message when the claim cannot be loaded (e.g. 403 for another customer's claim)", async () => {
    vi.mocked(useAuth).mockReturnValue({ user: { role: "CUSTOMER" } } as any)
    mockedApi.getClaimById.mockRejectedValue(new Error("403"))
    mockedApi.getClaimHistory.mockRejectedValue(new Error("403"))
    mockedApi.getClaimDocuments.mockRejectedValue(new Error("403"))
    renderWithProviders(<ClaimDetail />, { path: "/claims/7", routePath: "/claims/:id" })

    expect(await screen.findByText("Claim not found.")).toBeInTheDocument()
  })
})
