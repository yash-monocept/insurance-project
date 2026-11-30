"use client"

import React, { createContext, useCallback, useContext, useState, useEffect, ReactNode } from "react"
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
  /** True when the signed-in user has verified both email and mobile. */
  isVerified: boolean
  pendingRegistration: PendingRegistration | null
  /** Set by a login of an unverified account so it lands on the verify page first. */
  promptVerification: boolean
  clearVerificationPrompt: () => void
  login: (email: string, password: string) => Promise<AuthResponse>
  /** Step 1 of sign-up: sends the OTP. Does not sign the user in. */
  register: (data: RegisterRequest) => Promise<void>
  /** Step 2 of sign-up: verifies the OTP, creates the account and signs in. */
  verifyRegistration: (otpCode: string) => Promise<void>
  resendRegistrationOtp: () => Promise<void>
  cancelRegistration: () => void
  /** For signed-in users whose account was created before verification existed. */
  sendAccountOtp: () => Promise<void>
  verifyAccount: (otpCode: string) => Promise<void>
  /** Marks the current session as verified (e.g. the server says it already is). */
  markVerified: () => void
  logout: () => void
}

const AuthContext = createContext<AuthContextType | undefined>(undefined)

const VALID_ROLES = ["ADMIN", "AGENT", "CUSTOMER"]
const PENDING_KEY = "pendingRegistration"

/**
 * Reads a persisted session and discards anything unusable. A token without a
 * matching user (or an old user object without a valid role) causes redirect
 * loops and blank screens, so it is cleared instead.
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

  const [promptVerification, setPromptVerification] = useState(false)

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

  // Login always succeeds for valid credentials, verified or not. Callers check
  // the returned flags to send unverified users to the verification page.
  const login = async (email: string, password: string) => {
    const res = await authLogin({ email, password })
    const data = res.data.data
    setPromptVerification(!(data.emailVerified && data.phoneVerified))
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

  const sendAccountOtp = async () => {
    await authSendAccountOtp()
  }

  const verifyAccount = async (otpCode: string) => {
    const res = await authVerifyAccount(otpCode)
    startSession(res.data.data)
  }

  const markVerified = () => {
    if (!user) return
    const updated = { ...user, emailVerified: true, phoneVerified: true }
    setUser(updated)
    localStorage.setItem("user", JSON.stringify(updated))
  }

  const clearVerificationPrompt = useCallback(() => setPromptVerification(false), [])

  const logout = () => {
    setPromptVerification(false)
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
        promptVerification,
        clearVerificationPrompt,
        login,
        register,
        verifyRegistration,
        resendRegistrationOtp,
        cancelRegistration,
        sendAccountOtp,
        verifyAccount,
        markVerified,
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
