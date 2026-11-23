import { describe, expect, it } from "vitest"
import { cleanParams, DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE, pageSummary } from "./pagination"

describe("cleanParams", () => {
  it("drops empty, blank, null and undefined filters", () => {
    expect(cleanParams({ page: 1, status: "", keyword: "   ", role: null, active: undefined })).toEqual({ page: 1 })
  })

  it("keeps false and 0, which are meaningful filter values", () => {
    expect(cleanParams({ active: false, page: 0 })).toEqual({ active: false, page: 0 })
  })

  it("trims string values", () => {
    expect(cleanParams({ keyword: "  POL-1 " })).toEqual({ keyword: "POL-1" })
  })
})

describe("pageSummary", () => {
  it("describes a middle page", () => {
    expect(pageSummary({ currentPage: 2, pageSize: 10, totalRecords: 45 })).toEqual({ from: 11, to: 20, total: 45 })
  })

  it("caps the last page at the total", () => {
    expect(pageSummary({ currentPage: 5, pageSize: 10, totalRecords: 45 })).toEqual({ from: 41, to: 45, total: 45 })
  })

  it("returns zeros for an empty result", () => {
    expect(pageSummary({ currentPage: 1, pageSize: 10, totalRecords: 0 })).toEqual({ from: 0, to: 0, total: 0 })
  })
})

it("uses the SRS page size defaults (26.3)", () => {
  expect(DEFAULT_PAGE_SIZE).toBe(10)
  expect(MAX_PAGE_SIZE).toBe(100)
})
