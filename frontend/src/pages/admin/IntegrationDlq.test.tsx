import { beforeEach, describe, expect, it, vi } from "vitest"
import { screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import IntegrationDlq from "./IntegrationDlq"
import * as api from "@/services/api"
import { apiResponse, renderWithProviders } from "@/test/utils"
import type { IntegrationDlqEntry } from "@/types"

vi.mock("@/services/api", () => ({
  getIntegrationDlq: vi.fn(),
  retryIntegrationRequest: vi.fn(),
  replayIntegrationDlq: vi.fn(),
}))
vi.mock("sonner", () => ({ toast: Object.assign(vi.fn(), { error: vi.fn() }) }))

const mockedApi = vi.mocked(api)

const entries: IntegrationDlqEntry[] = [
  {
    correlationId: "11111111-1111-4111-8111-111111111111",
    partnerCode: "XBANK",
    messageType: "CLAIM.SURVEY.REQUEST",
    status: "FAILED",
    failureCode: "PARTNER_UNAVAILABLE",
    failureMessage: "Partner is unavailable",
    updatedAt: "2026-12-31T10:00:00Z",
    completedAt: null,
  },
  {
    correlationId: "22222222-2222-4222-8222-222222222222",
    partnerCode: "XBANK",
    messageType: "CLAIM.SURVEY.REQUEST",
    status: "DEAD_LETTERED",
    failureCode: "PAYLOAD_INVALID",
    failureMessage: "Bad callback payload",
    updatedAt: "2026-12-31T09:00:00Z",
    completedAt: null,
  },
]

describe("IntegrationDlq admin page", () => {
  beforeEach(() => vi.clearAllMocks())

  it("lists recoverable requests with status badges and failure details", async () => {
    mockedApi.getIntegrationDlq.mockResolvedValue(apiResponse(entries))

    renderWithProviders(<IntegrationDlq />, { path: "/admin/integration/dlq", routePath: "/admin/integration/dlq" })

    expect(await screen.findByText("11111111-1111-4111-8111-111111111111")).toBeInTheDocument()
    expect(screen.getByText("22222222-2222-4222-8222-222222222222")).toBeInTheDocument()
    expect(screen.getByText("Partner is unavailable")).toBeInTheDocument()
    expect(screen.getByText("Bad callback payload")).toBeInTheDocument()
    const badges = screen.getAllByTestId("integration-status-badge").map((b) => b.textContent)
    expect(badges).toEqual(["Failed", "Dead lettered"])
    expect(screen.getByText("PARTNER_UNAVAILABLE")).toBeInTheDocument()
    expect(screen.getByText("PAYLOAD_INVALID")).toBeInTheDocument()
  })

  it("shows an empty state when nothing is recoverable", async () => {
    mockedApi.getIntegrationDlq.mockResolvedValue(apiResponse([]))

    renderWithProviders(<IntegrationDlq />, { path: "/admin/integration/dlq", routePath: "/admin/integration/dlq" })

    expect(await screen.findByTestId("integration-dlq-empty")).toHaveTextContent(
      "No dead-lettered, failed or timed-out requests.",
    )
  })

  it("retries a failed request, shows the new correlation id and refreshes the list", async () => {
    mockedApi.getIntegrationDlq
      .mockResolvedValueOnce(apiResponse(entries))
      .mockResolvedValueOnce(apiResponse([entries[1]]))
    mockedApi.retryIntegrationRequest.mockResolvedValue(
      apiResponse({
        newCorrelationId: "33333333-3333-4333-8333-333333333333",
        originalCorrelationId: entries[0].correlationId,
        status: "AWAITING_CALLBACK",
        partnerReference: "XB-RETRIED",
      }),
    )

    renderWithProviders(<IntegrationDlq />, { path: "/admin/integration/dlq", routePath: "/admin/integration/dlq" })
    await screen.findByText("11111111-1111-4111-8111-111111111111")

    await userEvent.click(screen.getAllByRole("button", { name: "Retry" })[0])

    await waitFor(() =>
      expect(mockedApi.retryIntegrationRequest).toHaveBeenCalledWith("11111111-1111-4111-8111-111111111111"),
    )
    const result = await screen.findByTestId("recovery-result")
    expect(result).toHaveTextContent("33333333-3333-4333-8333-333333333333")
    expect(result).toHaveTextContent("AWAITING_CALLBACK")
    expect(result).toHaveTextContent("XB-RETRIED")
    await waitFor(() => expect(mockedApi.getIntegrationDlq).toHaveBeenCalledTimes(2))
  })

  it("replays a dead-lettered request", async () => {
    mockedApi.getIntegrationDlq.mockResolvedValue(apiResponse(entries))
    mockedApi.replayIntegrationDlq.mockResolvedValue(
      apiResponse({
        newCorrelationId: "44444444-4444-4444-8444-444444444444",
        originalCorrelationId: entries[1].correlationId,
        status: "AWAITING_CALLBACK",
        partnerReference: "XB-REPLAYED",
      }),
    )

    renderWithProviders(<IntegrationDlq />, { path: "/admin/integration/dlq", routePath: "/admin/integration/dlq" })
    await screen.findByText("22222222-2222-4222-8222-222222222222")

    await userEvent.click(screen.getAllByRole("button", { name: "Replay" })[1])

    await waitFor(() =>
      expect(mockedApi.replayIntegrationDlq).toHaveBeenCalledWith("22222222-2222-4222-8222-222222222222"),
    )
    expect(await screen.findByTestId("recovery-result")).toHaveTextContent(
      "44444444-4444-4444-8444-444444444444",
    )
    expect(mockedApi.retryIntegrationRequest).not.toHaveBeenCalled()
  })

  it("shows an error state with a working retry when the list fails to load", async () => {
    mockedApi.getIntegrationDlq
      .mockRejectedValueOnce(new Error("Network Error"))
      .mockResolvedValueOnce(apiResponse(entries))

    renderWithProviders(<IntegrationDlq />, { path: "/admin/integration/dlq", routePath: "/admin/integration/dlq" })

    expect(await screen.findByTestId("integration-dlq-error")).toHaveTextContent(
      "Unable to load the dead-letter list.",
    )

    await userEvent.click(screen.getByRole("button", { name: "Try again" }))

    expect(await screen.findByText("11111111-1111-4111-8111-111111111111")).toBeInTheDocument()
    expect(mockedApi.getIntegrationDlq).toHaveBeenCalledTimes(2)
  })
})
