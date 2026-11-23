import { describe, expect, it, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { Pagination } from "./Pagination"
import { page } from "@/test/utils"

describe("Pagination", () => {
  it("renders nothing when there are no records", () => {
    const { container } = render(<Pagination pageInfo={page([])} onPageChange={vi.fn()} />)
    expect(container).toBeEmptyDOMElement()
  })

  it("shows the range, total and current page", () => {
    render(<Pagination pageInfo={page(Array(10).fill({}), { currentPage: 2, totalRecords: 45 })} onPageChange={vi.fn()} />)

    expect(screen.getByRole("navigation", { name: "Pagination" })).toHaveTextContent("Showing 11–20 of 45")
    expect(screen.getByText("Page 2 of 5")).toBeInTheDocument()
  })

  it("disables Previous on the first page and Next on the last page", () => {
    const { rerender } = render(
      <Pagination pageInfo={page(Array(10).fill({}), { currentPage: 1, totalRecords: 25 })} onPageChange={vi.fn()} />,
    )
    expect(screen.getByRole("button", { name: "Previous page" })).toBeDisabled()
    expect(screen.getByRole("button", { name: "Next page" })).toBeEnabled()

    rerender(<Pagination pageInfo={page(Array(5).fill({}), { currentPage: 3, totalRecords: 25 })} onPageChange={vi.fn()} />)
    expect(screen.getByRole("button", { name: "Previous page" })).toBeEnabled()
    expect(screen.getByRole("button", { name: "Next page" })).toBeDisabled()
  })

  it("requests the neighbouring page", async () => {
    const onPageChange = vi.fn()
    render(<Pagination pageInfo={page(Array(10).fill({}), { currentPage: 2, totalRecords: 45 })} onPageChange={onPageChange} />)

    await userEvent.click(screen.getByRole("button", { name: "Next page" }))
    await userEvent.click(screen.getByRole("button", { name: "Previous page" }))

    expect(onPageChange.mock.calls).toEqual([[3], [1]])
  })

  it("disables both buttons while the next page is loading", () => {
    render(
      <Pagination pageInfo={page(Array(10).fill({}), { currentPage: 2, totalRecords: 45 })} onPageChange={vi.fn()} isFetching />,
    )
    expect(screen.getByRole("button", { name: "Previous page" })).toBeDisabled()
    expect(screen.getByRole("button", { name: "Next page" })).toBeDisabled()
  })
})
