import React from "react"
import { Badge, type BadgeProps } from "@/components/ui/badge"
import { formatIntegrationStatus } from "@/lib/integration"
import { cn } from "@/lib/utils"

const STATUS_STYLES: Record<string, { variant: BadgeProps["variant"]; className: string }> = {
  RECEIVED: { variant: "secondary", className: "" },
  VALIDATED: { variant: "secondary", className: "" },
  SUBMITTED: { variant: "secondary", className: "bg-blue-100 text-blue-800 dark:bg-blue-900/40 dark:text-blue-200" },
  AWAITING_CALLBACK: {
    variant: "secondary",
    className: "bg-amber-100 text-amber-800 dark:bg-amber-900/40 dark:text-amber-200",
  },
  CALLBACK_RECEIVED: {
    variant: "secondary",
    className: "bg-amber-100 text-amber-800 dark:bg-amber-900/40 dark:text-amber-200",
  },
  APPLIED: {
    variant: "secondary",
    className: "bg-emerald-100 text-emerald-800 dark:bg-emerald-900/40 dark:text-emerald-200",
  },
  COMPLETED: {
    variant: "secondary",
    className: "bg-emerald-100 text-emerald-800 dark:bg-emerald-900/40 dark:text-emerald-200",
  },
  FAILED: { variant: "destructive", className: "" },
  TIMED_OUT: { variant: "destructive", className: "" },
  DEAD_LETTERED: { variant: "destructive", className: "" },
}

export function IntegrationStatusBadge({
  status,
  className,
  testId,
}: {
  status?: string | null
  className?: string
  testId?: string
}) {
  const style = (status && STATUS_STYLES[status]) || { variant: "outline" as BadgeProps["variant"], className: "" }
  return (
    <Badge
      variant={style.variant}
      data-status={status ?? "UNKNOWN"}
      data-testid={testId ?? "integration-status-badge"}
      className={cn(style.className, className)}
    >
      {formatIntegrationStatus(status)}
    </Badge>
  )
}
