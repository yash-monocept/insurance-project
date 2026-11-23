import type { ReactElement, ReactNode } from "react"
import { render } from "@testing-library/react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { MemoryRouter, Route, Routes } from "react-router-dom"

/** A fresh QueryClient per test, with retries off so failures surface immediately. */
export function createTestQueryClient() {
  return new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
}

export function QueryWrapper({ children }: { children: ReactNode }) {
  return <QueryClientProvider client={createTestQueryClient()}>{children}</QueryClientProvider>
}

/** Renders `ui` at `path` inside a router (matching `routePath`) and a QueryClient. */
export function renderWithProviders(ui: ReactElement, { path = "/", routePath = "*" } = {}) {
  return render(
    <QueryClientProvider client={createTestQueryClient()}>
      <MemoryRouter initialEntries={[path]} future={{ v7_startTransition: true, v7_relativeSplatPath: true }}>
        <Routes>
          <Route path={routePath} element={ui} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

/** Shape of an axios response wrapping the backend's ApiResponse<T>. */
export function apiResponse<T>(data: T) {
  return { data: { success: true, message: "ok", data, timestamp: new Date().toISOString() } } as any
}

export function page<T>(records: T[], { currentPage = 1, pageSize = 10, totalRecords = records.length } = {}) {
  const totalPages = Math.max(1, Math.ceil(totalRecords / pageSize))
  return {
    records,
    currentPage,
    pageSize,
    totalRecords,
    totalPages,
    lastPage: currentPage >= totalPages,
    sortField: "createdDate",
    sortDirection: "desc",
  }
}
