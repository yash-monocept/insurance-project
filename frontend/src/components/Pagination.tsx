import { ChevronLeft, ChevronRight } from "lucide-react"
import { Button } from "@/components/ui/button"
import type { PageResponse } from "@/types"
import { pageSummary } from "@/lib/pagination"

interface PaginationProps {
  pageInfo?: PageResponse
  onPageChange: (page: number) => void
  isFetching?: boolean
}

/** Footer for server-paginated tables: "Showing 11–20 of 45" with previous/next controls. */
export function Pagination({ pageInfo, onPageChange, isFetching = false }: PaginationProps) {
  if (!pageInfo || pageInfo.totalRecords === 0) return null

  const { from, to, total } = pageSummary(pageInfo)
  const { currentPage, totalPages, lastPage } = pageInfo

  return (
    <nav
      aria-label="Pagination"
      className="flex flex-col gap-2 pt-4 sm:flex-row sm:items-center sm:justify-between"
    >
      <p className="text-sm text-gray-600 dark:text-gray-300">
        Showing <span className="font-medium">{from}</span>–<span className="font-medium">{to}</span> of{" "}
        <span className="font-medium">{total}</span>
      </p>
      <div className="flex items-center gap-2">
        <Button
          variant="outline"
          size="sm"
          onClick={() => onPageChange(currentPage - 1)}
          disabled={currentPage <= 1 || isFetching}
          aria-label="Previous page"
        >
          <ChevronLeft size={16} /> Previous
        </Button>
        <span className="text-sm text-gray-600 dark:text-gray-300">
          Page {currentPage} of {Math.max(totalPages, 1)}
        </span>
        <Button
          variant="outline"
          size="sm"
          onClick={() => onPageChange(currentPage + 1)}
          disabled={lastPage || isFetching}
          aria-label="Next page"
        >
          Next <ChevronRight size={16} />
        </Button>
      </div>
    </nav>
  )
}
