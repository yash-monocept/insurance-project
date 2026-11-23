import { beforeEach, describe, expect, it, vi } from "vitest"
import { screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import AdminPolicies from "./Policies"
import * as api from "@/services/api"
import { apiResponse, page, renderWithProviders } from "@/test/utils"

vi.mock("@/services/api", () => ({ getAllPolicies: vi.fn(), cancelPolicy: vi.fn() }))
vi.mock("sonner", () => ({ toast: Object.assign(vi.fn(), { error: vi.fn() }) }))

const mockedApi = vi.mocked(api)

function policy(id: number, status = "ACTIVE") {
  return {
    id, policyNumber: `POL-${id}`, customerName: `Customer ${id}`, planName: "Health Basic",
    productType: "HEALTH", coverageAmount: 100000, policyStatus: status,
  }
}

/** Simulates the backend: 25 policies, 10 per page, keyword match on policy number. */
function serveBackend() {
  const all = Array.from({ length: 25 }, (_, i) => policy(i + 1))
  mockedApi.getAllPolicies.mockImplementation(async (params: any) => {
    const matching = params.keyword ? all.filter((p) => p.policyNumber === params.keyword) : all
    const start = (params.page - 1) * params.size
    return apiResponse(page(matching.slice(start, start + params.size), {
      currentPage: params.page, pageSize: params.size, totalRecords: matching.length,
    }))
  })
}

describe("Admin Policies page", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    serveBackend()
  })

  it("loads the first page from the server instead of fetching everything", async () => {
    renderWithProviders(<AdminPolicies />)

    expect(await screen.findByText("POL-1")).toBeInTheDocument()
    expect(screen.queryByText("POL-11")).not.toBeInTheDocument()
    expect(screen.getByRole("navigation", { name: "Pagination" })).toHaveTextContent("Showing 1–10 of 25")
    expect(mockedApi.getAllPolicies).toHaveBeenCalledWith({ page: 1, size: 10 })
  })

  it("moves to the next page", async () => {
    renderWithProviders(<AdminPolicies />)
    await screen.findByText("POL-1")

    await userEvent.click(screen.getByRole("button", { name: "Next page" }))

    expect(await screen.findByText("POL-11")).toBeInTheDocument()
    expect(screen.getByText("Page 2 of 3")).toBeInTheDocument()
  })

  it("searches on the server, so records beyond the first page are found", async () => {
    renderWithProviders(<AdminPolicies />)
    await screen.findByText("POL-1")

    await userEvent.type(screen.getByPlaceholderText("Search policies..."), "POL-23")

    expect(await screen.findByText("POL-23")).toBeInTheDocument()
    await waitFor(() => expect(screen.queryByText("POL-1")).not.toBeInTheDocument())
    expect(mockedApi.getAllPolicies).toHaveBeenLastCalledWith({ keyword: "POL-23", page: 1, size: 10 })
  })

  it("filters by status on the server", async () => {
    renderWithProviders(<AdminPolicies />)
    await screen.findByText("POL-1")

    await userEvent.selectOptions(screen.getByRole("combobox"), "CANCELLED")

    await waitFor(() =>
      expect(mockedApi.getAllPolicies).toHaveBeenLastCalledWith({ status: "CANCELLED", page: 1, size: 10 }))
  })

  it("cancels a policy and refreshes the list", async () => {
    mockedApi.cancelPolicy.mockResolvedValue(apiResponse(policy(1, "CANCELLED")))
    renderWithProviders(<AdminPolicies />)
    await screen.findByText("POL-1")
    const callsBefore = mockedApi.getAllPolicies.mock.calls.length

    await userEvent.click(screen.getAllByRole("button", { name: /Cancel/ })[0])

    await waitFor(() => expect(mockedApi.cancelPolicy).toHaveBeenCalled())
    expect(mockedApi.cancelPolicy.mock.calls[0][0]).toBe(1)
    await waitFor(() => expect(mockedApi.getAllPolicies.mock.calls.length).toBeGreaterThan(callsBefore))
  })
})
