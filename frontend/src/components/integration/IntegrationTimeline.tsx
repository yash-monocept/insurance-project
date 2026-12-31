import React from "react"
import { IntegrationStatusBadge } from "@/components/integration/IntegrationStatusBadge"
import { formatIntegrationStatus } from "@/lib/integration"
import type { IntegrationTimelineEntry } from "@/types"

function formatChangedAt(value: string): string {
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString()
}

export function IntegrationTimeline({
  timeline,
  emptyMessage = "No status transitions recorded yet.",
}: {
  timeline?: IntegrationTimelineEntry[] | null
  emptyMessage?: string
}) {
  const entries = timeline ?? []
  if (entries.length === 0) {
    return <p className="text-sm text-gray-500 dark:text-gray-400">{emptyMessage}</p>
  }
  return (
    <ol aria-label="Integration status timeline" className="space-y-3">
      {entries.map((entry, index) => (
        <li
          key={`${entry.changedAt}-${entry.newStatus}-${index}`}
          data-testid="integration-timeline-entry"
          className="border-l-2 border-gray-200 dark:border-gray-700 pl-4"
        >
          <div className="flex flex-wrap items-center gap-2">
            <IntegrationStatusBadge status={entry.newStatus} />
            {entry.previousStatus && (
              <span className="text-xs text-gray-500 dark:text-gray-400">
                from {formatIntegrationStatus(entry.previousStatus)}
              </span>
            )}
            <span className="text-xs text-gray-500 dark:text-gray-400">
              {formatChangedAt(entry.changedAt)}
            </span>
          </div>
          {entry.reason && (
            <div className="mt-1 text-sm text-gray-700 dark:text-gray-300">{entry.reason}</div>
          )}
        </li>
      ))}
    </ol>
  )
}
