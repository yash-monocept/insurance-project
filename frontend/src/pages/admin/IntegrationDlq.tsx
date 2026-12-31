"use client"

import React, { useState } from "react"
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import {
  Table, TableBody, TableCell, TableHead, TableHeader, TableRow,
} from "@/components/ui/table"
import { useToast } from "@/components/ui/use-toast"
import {
  getIntegrationDlq,
  replayIntegrationDlq,
  retryIntegrationRequest,
} from "@/services/api"
import { extractApiErrorMessage } from "@/lib/integration"
import { IntegrationStatusBadge } from "@/components/integration/IntegrationStatusBadge"
import type { IntegrationDlqEntry, IntegrationRecoveryResponse } from "@/types"
import { RefreshCw, RotateCcw, PlayCircle } from "lucide-react"

function formatTimestamp(value?: string | null): string {
  if (!value) return "-"
  const parsed = new Date(value)
  return Number.isNaN(parsed.getTime()) ? value : parsed.toLocaleString()
}

export default function IntegrationDlq() {
  const { toast } = useToast()
  const queryClient = useQueryClient()
  const [recovery, setRecovery] = useState<
    (IntegrationRecoveryResponse & { mode: "retry" | "replay" }) | null
  >(null)

  const { data: entries, isLoading, isError, refetch } = useQuery({
    queryKey: ["integration-dlq"],
    queryFn: async () => {
      const res = await getIntegrationDlq()
      const body = res.data
      if (!body || body.success === false || !body.data) {
        throw new Error(body?.message || "Unable to load the dead-letter list.")
      }
      return body.data as IntegrationDlqEntry[]
    },
  })

  const recoveryMutation = useMutation({
    mutationFn: async ({ entry, mode }: { entry: IntegrationDlqEntry; mode: "retry" | "replay" }) => {
      const res =
        mode === "replay"
          ? await replayIntegrationDlq(entry.correlationId)
          : await retryIntegrationRequest(entry.correlationId)
      const body = res.data
      if (!body || body.success === false || !body.data) {
        throw new Error(body?.message || "The recovery request was not accepted.")
      }
      return body.data
    },
    onSuccess: (data, variables) => {
      setRecovery({ ...data, mode: variables.mode })
      queryClient.invalidateQueries({ queryKey: ["integration-dlq"] })
      toast({
        title: variables.mode === "replay" ? "Request replayed" : "Request retried",
        description: `New correlation id ${data.newCorrelationId} (${data.status}).`,
      })
    },
    onError: (error: any) => {
      toast({
        variant: "destructive",
        title: "Recovery failed",
        description: extractApiErrorMessage(error, "Could not retry the integration request."),
      })
    },
  })

  const pendingId = recoveryMutation.isPending
    ? recoveryMutation.variables?.entry.correlationId
    : undefined

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-gray-900 dark:text-gray-100">Integration DLQ</h1>
        <p className="text-gray-600 dark:text-gray-300">
          Failed, timed-out and dead-lettered partner requests. Retry or replay submits the
          same payload as a new request with a fresh correlation id; the original stays for audit.
        </p>
      </div>

      {recovery && (
        <div
          data-testid="recovery-result"
          className="rounded-md border border-emerald-300 bg-emerald-50 px-4 py-3 text-sm text-emerald-800 dark:border-emerald-800 dark:bg-emerald-950/40 dark:text-emerald-200"
        >
          {recovery.mode === "replay" ? "Replayed" : "Retried"}{" "}
          <span className="font-mono">{recovery.originalCorrelationId}</span> as new request{" "}
          <span className="font-mono">{recovery.newCorrelationId}</span> — status{" "}
          <span className="font-medium">{recovery.status}</span>
          {recovery.partnerReference ? (
            <>
              {" "}— partner reference <span className="font-mono">{recovery.partnerReference}</span>
            </>
          ) : null}
        </div>
      )}

      <Card>
        <CardHeader className="flex flex-row items-center justify-between gap-2">
          <CardTitle>Recoverable requests</CardTitle>
          <Button type="button" variant="outline" size="sm" onClick={() => refetch()}>
            <RefreshCw size={14} /> Refresh
          </Button>
        </CardHeader>
        <CardContent>
          {isLoading && (
            <p className="py-6 text-sm text-gray-500 dark:text-gray-400">Loading integration DLQ…</p>
          )}

          {isError && (
            <div
              role="alert"
              data-testid="integration-dlq-error"
              className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
            >
              <span>Unable to load the dead-letter list.</span>
              <Button type="button" variant="outline" size="sm" onClick={() => refetch()}>
                Try again
              </Button>
            </div>
          )}

          {!isLoading && !isError && (entries ?? []).length === 0 && (
            <p
              data-testid="integration-dlq-empty"
              className="py-8 text-center text-sm text-gray-500 dark:text-gray-400"
            >
              No dead-lettered, failed or timed-out requests.
            </p>
          )}

          {!isLoading && !isError && (entries ?? []).length > 0 && (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Correlation ID</TableHead>
                  <TableHead>Partner</TableHead>
                  <TableHead>Status</TableHead>
                  <TableHead>Failure</TableHead>
                  <TableHead>Updated</TableHead>
                  <TableHead className="text-right">Actions</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {(entries ?? []).map((entry) => {
                  const busy = pendingId === entry.correlationId
                  return (
                    <TableRow key={entry.correlationId}>
                      <TableCell className="font-mono text-xs break-all">
                        {entry.correlationId}
                      </TableCell>
                      <TableCell>{entry.partnerCode}</TableCell>
                      <TableCell>
                        <IntegrationStatusBadge status={entry.status} />
                      </TableCell>
                      <TableCell className="max-w-[260px] whitespace-normal">
                        {entry.failureCode && (
                          <div className="font-mono text-xs">{entry.failureCode}</div>
                        )}
                        {entry.failureMessage && (
                          <div className="text-xs text-gray-500 dark:text-gray-400 break-words">
                            {entry.failureMessage}
                          </div>
                        )}
                        {!entry.failureCode && !entry.failureMessage && (
                          <span className="text-xs text-gray-400">-</span>
                        )}
                      </TableCell>
                      <TableCell className="text-xs">{formatTimestamp(entry.updatedAt)}</TableCell>
                      <TableCell className="text-right">
                        <div className="flex flex-wrap justify-end gap-2">
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            disabled={busy}
                            onClick={() => recoveryMutation.mutate({ entry, mode: "retry" })}
                          >
                            <RotateCcw size={14} /> Retry
                          </Button>
                          <Button
                            type="button"
                            variant="outline"
                            size="sm"
                            disabled={busy}
                            onClick={() => recoveryMutation.mutate({ entry, mode: "replay" })}
                          >
                            <PlayCircle size={14} /> Replay
                          </Button>
                        </div>
                      </TableCell>
                    </TableRow>
                  )
                })}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>
    </div>
  )
}
