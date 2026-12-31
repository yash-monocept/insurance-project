import { useCallback, useEffect, useState } from "react"
import { getIntegrationRequestStatus } from "@/services/api"
import { extractApiErrorMessage, isTerminalIntegrationStatus } from "@/lib/integration"
import type { IntegrationRequestStatus } from "@/types"

export interface UseIntegrationStatusOptions {
  /** Delay before the first retry poll after an initial fetch. Doubles each poll. */
  initialDelayMs?: number
  /** Upper bound for the exponential backoff delay. */
  maxDelayMs?: number
  /** Consecutive transient failures tolerated before surfacing an error state. */
  maxConsecutiveErrors?: number
  /** Set false to pause polling without dropping the correlation id. */
  enabled?: boolean
}

export interface UseIntegrationStatusResult {
  status: IntegrationRequestStatus | null
  error: string | null
  isPolling: boolean
  /** Number of status requests made in the current polling run. */
  attempts: number
  /** Restarts polling from the beginning (used by the error/refresh action). */
  retry: () => void
}

interface FatalStatusError extends Error {
  __fatal?: boolean
}

/**
 * Polls `GET /api/integration/requests/{correlationId}` until a terminal
 * status is reached. Between polls the delay doubles from `initialDelayMs`
 * up to `maxDelayMs`. Transient network/5xx errors are retried with the same
 * backoff; 4xx contract errors (403, 400, ...) surface immediately. Every
 * pending timer is cleared when the correlation id changes or the component
 * unmounts so stale responses can never overwrite newer state.
 */
export function useIntegrationStatus(
  correlationId: string | null | undefined,
  options: UseIntegrationStatusOptions = {},
): UseIntegrationStatusResult {
  const {
    initialDelayMs = 1000,
    maxDelayMs = 15000,
    maxConsecutiveErrors = 3,
    enabled = true,
  } = options
  const [status, setStatus] = useState<IntegrationRequestStatus | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [isPolling, setIsPolling] = useState(false)
  const [attempts, setAttempts] = useState(0)
  const [restartToken, setRestartToken] = useState(0)

  const retry = useCallback(() => setRestartToken((token) => token + 1), [])

  useEffect(() => {
    if (!correlationId || !enabled) {
      setIsPolling(false)
      return
    }
    let cancelled = false
    let timer: ReturnType<typeof setTimeout> | undefined
    let delay = initialDelayMs
    let consecutiveErrors = 0
    let polls = 0

    setStatus(null)
    setError(null)
    setAttempts(0)
    setIsPolling(true)

    const scheduleNext = () => {
      const wait = delay
      delay = Math.min(delay * 2, maxDelayMs)
      timer = setTimeout(() => {
        void poll()
      }, wait)
    }

    const fail = (message: string) => {
      if (cancelled) return
      setError(message)
      setIsPolling(false)
    }

    const poll = async (): Promise<void> => {
      if (cancelled) return
      polls += 1
      setAttempts(polls)
      try {
        const response = await getIntegrationRequestStatus(correlationId)
        if (cancelled) return
        const body = response.data
        if (!body || body.success === false || !body.data) {
          const fatal: FatalStatusError = new Error(body?.message || "Unable to load integration status")
          fatal.__fatal = true
          throw fatal
        }
        const next = body.data
        consecutiveErrors = 0
        setStatus(next)
        setError(null)
        if (isTerminalIntegrationStatus(next.status)) {
          setIsPolling(false)
          return
        }
        scheduleNext()
      } catch (caught: any) {
        if (cancelled) return
        const httpStatus = caught?.response?.status as number | undefined
        const fatal =
          caught?.__fatal === true ||
          (httpStatus !== undefined && httpStatus >= 400 && httpStatus < 500 && httpStatus !== 408 && httpStatus !== 429)
        if (fatal) {
          fail(extractApiErrorMessage(caught, "Unable to load integration status"))
          return
        }
        consecutiveErrors += 1
        if (consecutiveErrors >= maxConsecutiveErrors) {
          fail(extractApiErrorMessage(caught, "The status service is unavailable. Please retry."))
          return
        }
        scheduleNext()
      }
    }

    void poll()

    return () => {
      cancelled = true
      if (timer !== undefined) clearTimeout(timer)
    }
  }, [correlationId, enabled, restartToken, initialDelayMs, maxDelayMs, maxConsecutiveErrors])

  return { status, error, isPolling, attempts, retry }
}
