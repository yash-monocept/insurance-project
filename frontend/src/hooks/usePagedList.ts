import { useState } from "react"
import { keepPreviousData, useQuery } from "@tanstack/react-query"
import type { AxiosResponse } from "axios"
import type { PageResponse } from "@/types"
import { cleanParams, DEFAULT_PAGE_SIZE } from "@/lib/pagination"

type Filters = Record<string, unknown>

interface UsePagedListOptions<T> {
  /** Cache key prefix. Keep the page's existing key so invalidateQueries([key]) still refreshes it. */
  queryKey: unknown[]
  fetcher: (params: Filters) => Promise<AxiosResponse<{ data: PageResponse<T> }>>
  /** Server-side filters (status, keyword, ...). Changing any of them returns to page 1. */
  filters?: Filters
  pageSize?: number
  enabled?: boolean
}

/**
 * Server-side paginated list backed by the API's page/size parameters.
 * The previous page stays on screen while the next one loads, so tables
 * and search boxes do not flash or lose focus.
 */
export function usePagedList<T = any>({
  queryKey,
  fetcher,
  filters = {},
  pageSize = DEFAULT_PAGE_SIZE,
  enabled = true,
}: UsePagedListOptions<T>) {
  const filterKey = JSON.stringify(cleanParams(filters))
  // The page belongs to one filter combination: new filters start again at page 1
  // without an extra request for the old page number.
  const [state, setState] = useState({ page: 1, filterKey })
  const page = state.filterKey === filterKey ? state.page : 1
  const setPage = (next: number) => setState({ page: Math.max(1, next), filterKey })

  const query = useQuery({
    queryKey: [...queryKey, filterKey, page, pageSize],
    queryFn: async () => {
      const res = await fetcher(cleanParams({ ...filters, page, size: pageSize }))
      return res.data.data
    },
    placeholderData: keepPreviousData,
    enabled,
  })

  return {
    records: query.data?.records ?? [],
    pageInfo: query.data,
    page,
    setPage,
    isLoading: query.isLoading,
    isFetching: query.isFetching,
    error: query.error,
  }
}
