import { describe, expect, it, vi } from "vitest"
import { act, renderHook, waitFor } from "@testing-library/react"
import { usePagedList } from "./usePagedList"
import { apiResponse, page, QueryWrapper } from "@/test/utils"

function fakeFetcher(totalRecords = 25) {
  return vi.fn(async (params: Record<string, unknown>) => {
    const currentPage = Number(params.page)
    return apiResponse(page([{ id: currentPage }], { currentPage, totalRecords }))
  })
}

describe("usePagedList", () => {
  it("requests page 1 with the default page size and drops empty filters", async () => {
    const fetcher = fakeFetcher()
    const { result } = renderHook(
      () => usePagedList({ queryKey: ["test"], fetcher, filters: { status: "", keyword: "" } }),
      { wrapper: QueryWrapper },
    )

    await waitFor(() => expect(result.current.pageInfo).toBeDefined())
    expect(fetcher).toHaveBeenCalledWith({ page: 1, size: 10 })
    expect(result.current.records).toEqual([{ id: 1 }])
  })

  it("sends server-side filters with the page", async () => {
    const fetcher = fakeFetcher()
    renderHook(
      () => usePagedList({ queryKey: ["test"], fetcher, filters: { status: "ACTIVE", keyword: "POL-1" }, pageSize: 20 }),
      { wrapper: QueryWrapper },
    )

    await waitFor(() => expect(fetcher).toHaveBeenCalled())
    expect(fetcher).toHaveBeenCalledWith({ status: "ACTIVE", keyword: "POL-1", page: 1, size: 20 })
  })

  it("fetches the requested page", async () => {
    const fetcher = fakeFetcher()
    const { result } = renderHook(() => usePagedList({ queryKey: ["test"], fetcher }), { wrapper: QueryWrapper })
    await waitFor(() => expect(result.current.pageInfo).toBeDefined())

    act(() => result.current.setPage(3))

    await waitFor(() => expect(result.current.pageInfo?.currentPage).toBe(3))
    expect(fetcher).toHaveBeenLastCalledWith({ page: 3, size: 10 })
  })

  it("goes back to page 1 when a filter changes", async () => {
    const fetcher = fakeFetcher()
    const { result, rerender } = renderHook(
      ({ status }) => usePagedList({ queryKey: ["test"], fetcher, filters: { status } }),
      { wrapper: QueryWrapper, initialProps: { status: "ACTIVE" } },
    )
    await waitFor(() => expect(result.current.pageInfo).toBeDefined())
    act(() => result.current.setPage(2))
    await waitFor(() => expect(result.current.page).toBe(2))

    rerender({ status: "CANCELLED" })

    expect(result.current.page).toBe(1)
    await waitFor(() => expect(fetcher).toHaveBeenLastCalledWith({ status: "CANCELLED", page: 1, size: 10 }))
    // The stale page 2 is never requested for the new filter.
    expect(fetcher).not.toHaveBeenCalledWith({ status: "CANCELLED", page: 2, size: 10 })
  })

  it("never asks for a page below 1", async () => {
    const fetcher = fakeFetcher()
    const { result } = renderHook(() => usePagedList({ queryKey: ["test"], fetcher }), { wrapper: QueryWrapper })
    await waitFor(() => expect(result.current.pageInfo).toBeDefined())

    act(() => result.current.setPage(0))

    expect(result.current.page).toBe(1)
  })
})
