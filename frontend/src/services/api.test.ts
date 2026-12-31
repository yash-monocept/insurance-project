import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import type { InternalAxiosRequestConfig } from "axios"
import { AxiosError, AxiosHeaders } from "axios"
import {
  api,
  getIntegrationDlq,
  getIntegrationRequestStatus,
  replayIntegrationDlq,
  retryIntegrationRequest,
  submitClaimSurvey,
} from "./api"

// The interceptors are the security glue between the SPA and the JWT backend:
// every request must carry the token, and a 401 must end the session.
type Handler<T> = { fulfilled: (value: T) => T; rejected?: (error: unknown) => unknown }
const requestInterceptor = () => (api.interceptors.request as any).handlers[0] as Handler<InternalAxiosRequestConfig>
const responseInterceptor = () => (api.interceptors.response as any).handlers[0] as Handler<unknown>

function unauthorized() {
  return new AxiosError("Unauthorized", "ERR_BAD_REQUEST", undefined, undefined, {
    status: 401, statusText: "Unauthorized", headers: {}, config: { headers: new AxiosHeaders() }, data: {},
  })
}

describe("request interceptor", () => {
  it("adds the bearer token when the user is logged in", () => {
    localStorage.setItem("token", "abc.def.ghi")
    const config = requestInterceptor().fulfilled({ headers: new AxiosHeaders() } as InternalAxiosRequestConfig)
    expect(config.headers.Authorization).toBe("Bearer abc.def.ghi")
  })

  it("sends no Authorization header when logged out", () => {
    const config = requestInterceptor().fulfilled({ headers: new AxiosHeaders() } as InternalAxiosRequestConfig)
    expect(config.headers.Authorization).toBeUndefined()
  })
})

describe("response interceptor", () => {
  const originalLocation = window.location

  beforeEach(() => {
    Object.defineProperty(window, "location", {
      configurable: true,
      value: { ...originalLocation, pathname: "/admin/policies", href: "/admin/policies" },
    })
  })

  afterEach(() => {
    Object.defineProperty(window, "location", { configurable: true, value: originalLocation })
  })

  it("clears the session and redirects to /login on 401", async () => {
    localStorage.setItem("token", "expired")
    localStorage.setItem("user", "{}")

    await expect(responseInterceptor().rejected!(unauthorized())).rejects.toBeInstanceOf(AxiosError)

    expect(localStorage.getItem("token")).toBeNull()
    expect(localStorage.getItem("user")).toBeNull()
    expect(window.location.href).toBe("/login")
  })

  it("does not redirect when already on the login page, so the error can be shown", async () => {
    window.location.pathname = "/login"
    window.location.href = "/login?x"

    await expect(responseInterceptor().rejected!(unauthorized())).rejects.toBeInstanceOf(AxiosError)

    expect(window.location.href).toBe("/login?x")
  })

  it("leaves the session alone for other errors such as 403", async () => {
    localStorage.setItem("token", "valid")
    const forbidden = unauthorized()
    forbidden.response!.status = 403

    await expect(responseInterceptor().rejected!(forbidden)).rejects.toBe(forbidden)

    expect(localStorage.getItem("token")).toBe("valid")
  })
})

it("calls the backend through the /api base path proxied by Vite", () => {
  expect(api.defaults.baseURL).toBe("/api")
})

describe("partner integration API client (M5/M9)", () => {
  it("submits the envelope to the claim-surveys endpoint", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({ data: { success: true } } as any)
    const envelope = { header: { messageType: "CLAIM.SURVEY.REQUEST" }, request: {} } as any

    await submitClaimSurvey(envelope)

    expect(post).toHaveBeenCalledWith("/integration/claim-surveys", envelope)
  })

  it("uses the status, DLQ list, retry and replay endpoints", async () => {
    const get = vi.spyOn(api, "get").mockResolvedValue({ data: { success: true } } as any)
    const post = vi.spyOn(api, "post").mockResolvedValue({ data: { success: true } } as any)

    await getIntegrationRequestStatus("corr-1")
    await getIntegrationDlq()
    await retryIntegrationRequest("corr-1")
    await replayIntegrationDlq("corr-2")

    expect(get).toHaveBeenNthCalledWith(1, "/integration/requests/corr-1")
    expect(get).toHaveBeenNthCalledWith(2, "/admin/integration/dlq")
    expect(post).toHaveBeenNthCalledWith(1, "/admin/integration/retry/corr-1")
    expect(post).toHaveBeenNthCalledWith(2, "/admin/integration/dlq/replay/corr-2")
  })
})
