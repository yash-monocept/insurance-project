"use client"

import React, { createContext, useContext, useState, useEffect, ReactNode } from "react"
import {
  authLogin,
  authRegister,
  authVerifyRegistration,
  authResendRegistrationOtp,
  authSendAccountOtp,
  authVerifyAccount,
  type AuthResponse,
  type RegisterRequest,
} from "@/services/api"

/** A sign-up that is waiting for its OTP. No account exists until it is verified. */
export interface PendingRegistration {
  email: string
  mobileNumber: string
}

interface AuthContextType {
  token: string | null
  user: AuthResponse | null
  isAuthenticated: boolean
  isLoading: boolean
  /** True when the signed-in user has completed account verification. */
  isVerified: boolean
  pendingRegistration: PendingRegistration | null
  /** Signs in with an email address or mobile number. */
  login: (identifier: string, password: string) => Promise<AuthResponse>
  /** Step 1 of sign-up: sends the OTP. Does not sign the user in. */
  register: (data: RegisterRequest) => Promise<void>
  /** Step 2 of sign-up: verifies the OTP, creates the account and signs in. */
  verifyRegistration: (otpCode: string) => Promise<void>
  resendRegistrationOtp: () => Promise<void>
  cancelRegistration: () => void
  /** Existing, unverified accounts: send a fresh OTP (password re-checked by the server). */
  sendAccountOtp: (identifier: string, password: string) => Promise<void>
  /** Existing, unverified accounts: verify both contacts and start the session. */
  verifyAccount: (identifier: string, password: string, otpCode: string) => Promise<AuthResponse>
  logout: () => void
}

const AuthContext = createContext<AuthContextType | undefined>(undefined)

const VALID_ROLES = ["ADMIN", "AGENT", "CUSTOMER"]
const PENDING_KEY = "pendingRegistration"

/**
 * Reads a persisted session and discards anything unusable. Only fully
 * verified accounts are restored: an unverified account must complete
 * verification at sign-in before it can use the application.
 */
function readSession(): { token: string | null; user: AuthResponse | null } {
  const token = localStorage.getItem("token")
  const raw = localStorage.getItem("user")
  if (!token || !raw) {
    localStorage.removeItem("token")
    localStorage.removeItem("user")
    return { token: null, user: null }
  }
  try {
    const user = JSON.parse(raw) as AuthResponse
    if (!user || !VALID_ROLES.includes(user.role)) throw new Error("invalid session")
    if (user.emailVerified !== true || user.phoneVerified !== true) throw new Error("unverified session")
    return { token, user }
  } catch {
    localStorage.removeItem("token")
    localStorage.removeItem("user")
    return { token: null, user: null }
  }
}

function readPendingRegistration(): PendingRegistration | null {
  try {
    const raw = sessionStorage.getItem(PENDING_KEY)
    if (!raw) return null
    const parsed = JSON.parse(raw) as PendingRegistration
    return parsed?.email ? parsed : null
  } catch {
    return null
  }
}

function writePendingRegistration(pending: PendingRegistration | null) {
  try {
    if (pending) sessionStorage.setItem(PENDING_KEY, JSON.stringify(pending))
    else sessionStorage.removeItem(PENDING_KEY)
  } catch {
    // Storage unavailable: the pending sign-up just won't survive a reload.
  }
}

const initialSession = readSession()

export function AuthProvider({ children }: { children: ReactNode }) {
  const [token, setToken] = useState<string | null>(initialSession.token)
  const [user, setUser] = useState<AuthResponse | null>(initialSession.user)
  const [isLoading, setIsLoading] = useState(true)
  const [pendingRegistration, setPendingRegistration] = useState<PendingRegistration | null>(
    readPendingRegistration
  )

  useEffect(() => {
    setIsLoading(false)
  }, [])

  const isAuthenticated = !!token
  const isVerified = !!user?.emailVerified && !!user?.phoneVerified

  const startSession = (data: AuthResponse) => {
    setToken(data.token)
    setUser(data)
    localStorage.setItem("token", data.token)
    localStorage.setItem("user", JSON.stringify(data))
  }

  const updatePending = (pending: PendingRegistration | null) => {
    setPendingRegistration(pending)
    writePendingRegistration(pending)
  }

  // The server only returns a token for a verified account. An unverified
  // account gets ACCOUNT_NOT_VERIFIED and must finish verification first.
  const login = async (identifier: string, password: string) => {
    const res = await authLogin({ identifier, password })
    const data = res.data.data
    startSession(data)
    return data
  }

  const register = async (data: RegisterRequest) => {
    const res = await authRegister(data)
    const sent = res.data.data
    updatePending({ email: sent.email, mobileNumber: sent.mobileNumber })
  }

  const verifyRegistration = async (otpCode: string) => {
    if (!pendingRegistration) throw new Error("No pending registration")
    const res = await authVerifyRegistration({ email: pendingRegistration.email, otpCode })
    updatePending(null)
    startSession(res.data.data)
  }

  const resendRegistrationOtp = async () => {
    if (!pendingRegistration) throw new Error("No pending registration")
    await authResendRegistrationOtp(pendingRegistration.email)
  }

  const cancelRegistration = () => updatePending(null)

  const sendAccountOtp = async (identifier: string, password: string) => {
    await authSendAccountOtp(identifier, password)
  }

  const verifyAccount = async (identifier: string, password: string, otpCode: string) => {
    const res = await authVerifyAccount(identifier, password, otpCode)
    startSession(res.data.data)
    return res.data.data
  }

  const logout = () => {
    setToken(null)
    setUser(null)
    localStorage.removeItem("token")
    localStorage.removeItem("user")
  }

  return (
    <AuthContext.Provider
      value={{
        token,
        user,
        isAuthenticated,
        isLoading,
        isVerified,
        pendingRegistration,
        login,
        register,
        verifyRegistration,
        resendRegistrationOtp,
        cancelRegistration,
        sendAccountOtp,
        verifyAccount,
        logout,
      }}
    >
      {children}
    </AuthContext.Provider>
  )
}

export function useAuth() {
  const context = useContext(AuthContext)
  if (!context) throw new Error("useAuth must be used within AuthProvider")
  return context
}
