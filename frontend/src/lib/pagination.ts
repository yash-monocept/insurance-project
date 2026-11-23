import type { PageResponse } from "@/types"

/** Matches the backend default page size (SRS 26.3). The backend rejects sizes above 100. */
export const DEFAULT_PAGE_SIZE = 10
export const MAX_PAGE_SIZE = 100

type Params = Record<string, unknown>

/**
 * Drops empty filter values so they are not sent as query parameters.
 * An empty string such as `status=""` would otherwise reach Spring's enum
 * conversion, and a blank keyword would be sent for nothing.
 */
export function cleanParams<T extends Params>(params: T): Partial<T> {
  const result: Params = {}
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null) continue
    if (typeof value === "string" && value.trim() === "") continue
    result[key] = typeof value === "string" ? value.trim() : value
  }
  return result as Partial<T>
}

/** "Showing 11–20 of 45" numbers for a page returned by the backend. */
export function pageSummary(page: Pick<PageResponse, "currentPage" | "pageSize" | "totalRecords">) {
  if (!page.totalRecords) return { from: 0, to: 0, total: 0 }
  const from = (page.currentPage - 1) * page.pageSize + 1
  const to = Math.min(page.currentPage * page.pageSize, page.totalRecords)
  return { from, to, total: page.totalRecords }
}
