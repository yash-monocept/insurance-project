import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { act, renderHook } from "@testing-library/react"
import { useIntegrationStatus } from "./useIntegrationStatus"
import * as api from "@/services/api"
import { apiResponse } from "@/test/utils"
import type { IntegrationRequestStatus, IntegrationStatus } from "@/types"

vi.mock("@/services/api", () => ({
  getIntegrationRequestStatus: vi.fn(),
}))

const mockedGetStatus = vi.mocked(api.getIntegrationRequestStatus)

function statusPayload(
  status: IntegrationStatus,
  overrides: Partial<IntegrationRequestStatus> = {},
): IntegrationRequestStatus {
  return {
    correlationId: "corr-1",
    partnerCode: "XBANK",
    messageType: "CLAIM.SURVEY.REQUEST",
    status,
    partnerReference: "XB-REF-1",
    failureCode: null,
    failureMessage: null,
    createdAt: "2026-12-31T10:00:00Z",
    updatedAt: "2026-12-31T10:00:00Z",
    completedAt: null,
    timeline: [],
    ...overrides,
  }
}

async function flush(times = 4) {
  await act(async () => {
    for (let i = 0; i < times; i += 1) await Promise.resolve()
  })
}

describe("useIntegrationStatus", () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it("polls immediately then backs off exponentially until a terminal status", async () => {
    mockedGetStatus
      .mockResolvedValueOnce(apiResponse(statusPayload("AWAITING_CALLBACK")))
      .mockResolvedValueOnce(apiResponse(statusPayload("APPLIED")))
      .mockResolvedValueOnce(apiResponse(statusPayload("COMPLETED")))

    const { result } = renderHook(() =>
      useIntegrationStatus("corr-1", { initialDelayMs: 1000, maxDelayMs: 10000 }),
    )
    await flush()

    expect(mockedGetStatus).toHaveBeenCalledTimes(1)
    expect(mockedGetStatus).toHaveBeenCalledWith("corr-1")
    expect(result.current.status?.status).toBe("AWAITING_CALLBACK")
    expect(result.current.isPolling).toBe(true)
    expect(result.current.attempts).toBe(1)
    expect(result.current.error).toBeNull()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(999)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)
    expect(result.current.status?.status).toBe("APPLIED")
    expect(result.current.attempts).toBe(2)

    // Second interval is the doubled 2000ms.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1999)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(3)
    expect(result.current.status?.status).toBe("COMPLETED")
    expect(result.current.isPolling).toBe(false)
    expect(result.current.attempts).toBe(3)

    // Terminal status stops polling entirely.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60000)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(3)
  })

  it("caps the backoff delay at maxDelayMs", async () => {
    mockedGetStatus.mockResolvedValue(apiResponse(statusPayload("AWAITING_CALLBACK")))

    const { result } = renderHook(() =>
      useIntegrationStatus("corr-1", { initialDelayMs: 1000, maxDelayMs: 1500 }),
    )
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1000)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)

    // Doubling 1000 would be 2000; the cap keeps it at 1500.
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1499)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(3)
    expect(result.current.isPolling).toBe(true)
  })

  it("retries transient failures, then surfaces an error and supports retry()", async () => {
    const transient = Object.assign(new Error("network down"), { response: { status: 500 } })
    mockedGetStatus.mockRejectedValue(transient)

    const { result } = renderHook(() =>
      useIntegrationStatus("corr-1", {
        initialDelayMs: 1000,
        maxDelayMs: 10000,
        maxConsecutiveErrors: 3,
      }),
    )
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)
    expect(result.current.error).toBeNull()
    expect(result.current.isPolling).toBe(true)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1000)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)
    expect(result.current.error).toBeNull()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(2000)
    })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(3)
    expect(result.current.error).toBe("network down")
    expect(result.current.isPolling).toBe(false)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(30000)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(3)

    mockedGetStatus.mockResolvedValue(apiResponse(statusPayload("COMPLETED")))
    act(() => {
      result.current.retry()
    })
    await flush()

    expect(mockedGetStatus).toHaveBeenCalledTimes(4)
    expect(result.current.error).toBeNull()
    expect(result.current.status?.status).toBe("COMPLETED")
    expect(result.current.isPolling).toBe(false)
  })

  it("surfaces 4xx contract errors immediately without retrying", async () => {
    mockedGetStatus.mockRejectedValue({
      response: {
        status: 403,
        data: { success: false, error: { code: "IDENTITY_MISMATCH", message: "Not your request" } },
      },
    })

    const { result } = renderHook(() =>
      useIntegrationStatus("corr-1", { initialDelayMs: 1000, maxDelayMs: 10000 }),
    )
    await flush()

    expect(result.current.error).toBe("IDENTITY_MISMATCH: Not your request")
    expect(result.current.isPolling).toBe(false)
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)

    await act(async () => {
      await vi.advanceTimersByTimeAsync(60000)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)
  })

  it("treats an ApiResponse success=false body as a fatal error", async () => {
    mockedGetStatus.mockResolvedValue({
      data: { success: false, message: "No such request", data: null },
    } as any)

    const { result } = renderHook(() => useIntegrationStatus("corr-1"))
    await flush()

    expect(result.current.error).toBe("No such request")
    expect(result.current.isPolling).toBe(false)
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)
  })

  it("ignores stale responses after the correlation id changes", async () => {
    let resolveFirst!: (value: any) => void
    const first = new Promise<any>((resolve) => {
      resolveFirst = resolve
    })
    mockedGetStatus
      .mockImplementationOnce(() => first)
      .mockResolvedValueOnce(apiResponse(statusPayload("COMPLETED", { correlationId: "corr-2" })))

    const { result, rerender } = renderHook(
      ({ id }: { id: string }) => useIntegrationStatus(id),
      { initialProps: { id: "corr-1" } },
    )
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)

    rerender({ id: "corr-2" })
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(2)
    expect(result.current.status?.correlationId).toBe("corr-2")
    expect(result.current.status?.status).toBe("COMPLETED")

    await act(async () => {
      resolveFirst(apiResponse(statusPayload("AWAITING_CALLBACK", { correlationId: "corr-1" })))
      await Promise.resolve()
      await Promise.resolve()
    })

    expect(result.current.status?.correlationId).toBe("corr-2")
    expect(result.current.status?.status).toBe("COMPLETED")
  })

  it("clears the pending timer on unmount", async () => {
    mockedGetStatus.mockResolvedValue(apiResponse(statusPayload("AWAITING_CALLBACK")))

    const { unmount } = renderHook(() =>
      useIntegrationStatus("corr-1", { initialDelayMs: 1000, maxDelayMs: 10000 }),
    )
    await flush()
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)

    unmount()
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60000)
    })
    expect(mockedGetStatus).toHaveBeenCalledTimes(1)
  })

  it("does not poll while disabled", async () => {
    const { result } = renderHook(() =>
      useIntegrationStatus("corr-1", { enabled: false }),
    )
    await flush()

    expect(mockedGetStatus).not.toHaveBeenCalled()
    expect(result.current.isPolling).toBe(false)
  })
})
