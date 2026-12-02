import { beforeEach, describe, expect, it, vi } from "vitest"
import { act, renderHook } from "@testing-library/react"
import type { ReactNode } from "react"
import { apiResponse } from "@/test/utils"

vi.mock("@/services/api", () => ({
  authLogin: vi.fn(),
  authRegister: vi.fn(),
  authVerifyRegistration: vi.fn(),
  authResendRegistrationOtp: vi.fn(),
  authSendAccountOtp: vi.fn(),
  authVerifyAccount: vi.fn(),
}))

const session = {
  token: "jwt-token",
  tokenType: "Bearer",
  email: "alice@example.com",
  mobileNumber: "9876543210",
  role: "CUSTOMER",
  fullName: "Alice",
  emailVerified: true,
  phoneVerified: true,
  expiryTime: Date.now() + 60_000,
}

// AuthContext reads localStorage once at import time, so each test re-imports it.
async function loadAuth() {
  vi.resetModules()
  const api = await import("@/services/api")
  const auth = await import("./AuthContext")
  const wrapper = ({ children }: { children: ReactNode }) => <auth.AuthProvider>{children}</auth.AuthProvider>
  const { result } = renderHook(() => auth.useAuth(), { wrapper })
  return { api: vi.mocked(api), result }
}

describe("AuthContext", () => {
  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
  })

  it("starts logged out with no stored session", async () => {
    const { result } = await loadAuth()
    expect(result.current.isAuthenticated).toBe(false)
    expect(result.current.user).toBeNull()
  })

  it("restores a valid stored session", async () => {
    localStorage.setItem("token", session.token)
    localStorage.setItem("user", JSON.stringify(session))

    const { result } = await loadAuth()

    expect(result.current.isAuthenticated).toBe(true)
    expect(result.current.user?.role).toBe("CUSTOMER")
  })

  it.each([
    ["a token without a user", () => localStorage.setItem("token", "t")],
    ["corrupt user JSON", () => { localStorage.setItem("token", "t"); localStorage.setItem("user", "{not json") }],
    ["an unknown role", () => { localStorage.setItem("token", "t"); localStorage.setItem("user", JSON.stringify({ ...session, role: "ROOT" })) }],
    ["an unverified session", () => {
      localStorage.setItem("token", "t")
      localStorage.setItem("user", JSON.stringify({ ...session, emailVerified: false, phoneVerified: false }))
    }],
  ])("discards %s instead of looping between pages", async (_label, seed) => {
    seed()

    const { result } = await loadAuth()

    expect(result.current.isAuthenticated).toBe(false)
    expect(localStorage.getItem("token")).toBeNull()
  })

  it("stores the token and user after a successful login", async () => {
    const { api, result } = await loadAuth()
    api.authLogin.mockResolvedValue(apiResponse(session))

    await act(() => result.current.login("alice@example.com", "Secret@123"))

    expect(api.authLogin).toHaveBeenCalledWith({ identifier: "alice@example.com", password: "Secret@123" })
    expect(result.current.isAuthenticated).toBe(true)
    expect(result.current.isVerified).toBe(true)
    expect(localStorage.getItem("token")).toBe("jwt-token")
    expect(JSON.parse(localStorage.getItem("user")!).email).toBe("alice@example.com")
  })

  it("signs in with a mobile number as the identifier", async () => {
    const { api, result } = await loadAuth()
    api.authLogin.mockResolvedValue(apiResponse(session))

    await act(() => result.current.login("9876543210", "Secret@123"))

    expect(api.authLogin).toHaveBeenCalledWith({ identifier: "9876543210", password: "Secret@123" })
    expect(result.current.isAuthenticated).toBe(true)
  })

  it("keeps the user logged out when login fails", async () => {
    const { api, result } = await loadAuth()
    api.authLogin.mockRejectedValue(new Error("401"))

    await expect(act(() => result.current.login("alice@example.com", "wrong"))).rejects.toThrow("401")

    expect(result.current.isAuthenticated).toBe(false)
    expect(localStorage.getItem("token")).toBeNull()
  })

  it("does not start a session when the account still needs verification", async () => {
    const { api, result } = await loadAuth()
    api.authLogin.mockRejectedValue({
      response: {
        status: 403,
        data: { errorType: "ACCOUNT_NOT_VERIFIED", message: "Verify your account" },
      },
    })

    await expect(act(() => result.current.login("alice@example.com", "Secret@123"))).rejects.toBeTruthy()

    expect(result.current.isAuthenticated).toBe(false)
    expect(result.current.isVerified).toBe(false)
    expect(localStorage.getItem("token")).toBeNull()
  })

  it("does not sign in on register; only after the sign-up OTP is verified", async () => {
    const { api, result } = await loadAuth()
    api.authRegister.mockResolvedValue(apiResponse({
      email: "bob@example.com", mobileNumber: "9876543210", message: "sent", otpExpiryMinutes: 10,
    }))
    api.authVerifyRegistration.mockResolvedValue(apiResponse({
      ...session, email: "bob@example.com", emailVerified: true, phoneVerified: true,
    }))

    await act(() => result.current.register({
      fullName: "Bob", email: "bob@example.com", password: "Secret@123", mobileNumber: "9876543210",
    }))

    expect(result.current.isAuthenticated).toBe(false)
    expect(result.current.pendingRegistration).toEqual({ email: "bob@example.com", mobileNumber: "9876543210" })

    await act(() => result.current.verifyRegistration("123456"))

    expect(api.authVerifyRegistration).toHaveBeenCalledWith({ email: "bob@example.com", otpCode: "123456" })
    expect(result.current.isAuthenticated).toBe(true)
    expect(result.current.isVerified).toBe(true)
    expect(result.current.pendingRegistration).toBeNull()
  })

  it("verifies an existing account and stores the fresh session", async () => {
    const { api, result } = await loadAuth()
    api.authVerifyAccount.mockResolvedValue(apiResponse({
      ...session, token: "fresh-token", emailVerified: true, phoneVerified: true,
    }))

    await act(() => result.current.verifyAccount("alice@example.com", "Secret@123", "123456"))

    expect(api.authVerifyAccount).toHaveBeenCalledWith("alice@example.com", "Secret@123", "123456")
    expect(result.current.isVerified).toBe(true)
    expect(result.current.isAuthenticated).toBe(true)
    expect(localStorage.getItem("token")).toBe("fresh-token")
  })

  it("sends an account OTP with the credentials needed to re-check the password", async () => {
    const { api, result } = await loadAuth()

    await act(() => result.current.sendAccountOtp("9876543210", "Secret@123"))

    expect(api.authSendAccountOtp).toHaveBeenCalledWith("9876543210", "Secret@123")
  })

  it("clears everything on logout", async () => {
    localStorage.setItem("token", session.token)
    localStorage.setItem("user", JSON.stringify(session))
    const { result } = await loadAuth()

    act(() => result.current.logout())

    expect(result.current.isAuthenticated).toBe(false)
    expect(localStorage.getItem("token")).toBeNull()
    expect(localStorage.getItem("user")).toBeNull()
  })
})
