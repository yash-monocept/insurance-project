"use client"

import React, { useEffect, useState } from "react"
import { Navigate, useNavigate } from "react-router-dom"
import { ShieldCheck } from "lucide-react"
import { useAuth } from "@/context/AuthContext"
import { useToast } from "@/components/ui/use-toast"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { Button } from "@/components/ui/button"
import { OtpCodeForm } from "@/components/OtpCodeForm"
import { apiErrorMessage } from "@/lib/otp"
import { dashboardForRole } from "@/lib/roles"

/**
 * Verification for signed-in users whose account existed before email/phone
 * verification was introduced. They can use the app meanwhile; a banner in
 * each layout links back here until they verify.
 */
export default function VerifyAccount() {
  const { user, isVerified, sendAccountOtp, verifyAccount, markVerified, clearVerificationPrompt } = useAuth()
  const { toast } = useToast()
  const navigate = useNavigate()
  const [codeSent, setCodeSent] = useState(false)
  const [sending, setSending] = useState(false)
  const [sendError, setSendError] = useState<string | null>(null)

  // Shown once after login; "Skip for now" must not bring the user back here.
  useEffect(() => {
    clearVerificationPrompt()
  }, [clearVerificationPrompt])

  if (!user) return <Navigate to="/login" replace />
  const home = dashboardForRole(user.role)
  if (isVerified) return <Navigate to={home} replace />

  const sendCode = async () => {
    try {
      await sendAccountOtp()
      toast({ title: "Code sent", description: "Check your email and phone for the 6-digit code." })
    } catch (err: any) {
      // A stale stored session may not know the account was already verified.
      if (err?.response?.data?.errorType === "ALREADY_VERIFIED") {
        markVerified()
        return
      }
      throw err
    }
  }

  const handleFirstSend = async () => {
    setSendError(null)
    setSending(true)
    try {
      await sendCode()
      setCodeSent(true)
    } catch (err: any) {
      setSendError(apiErrorMessage(err, "Could not send the code. Please try again."))
    } finally {
      setSending(false)
    }
  }

  const handleVerify = async (code: string) => {
    await verifyAccount(code)
    toast({ title: "Account verified", description: "Your email and phone are now verified." })
    navigate(home, { replace: true })
  }

  return (
    <Card className="w-full max-w-md mx-auto mt-10 shadow-xl">
      <CardHeader className="text-center">
        <div className="flex justify-center mb-2">
          <div className="w-12 h-12 rounded-full bg-blue-50 dark:bg-blue-950/40 flex items-center justify-center text-blue-600 dark:text-blue-300">
            <ShieldCheck size={24} />
          </div>
        </div>
        <CardTitle className="text-2xl">Verify your account</CardTitle>
        <CardDescription>
          {codeSent
            ? "Enter the 6-digit code we sent to your email and phone."
            : "Confirm your email and mobile number to secure your account."}
        </CardDescription>
      </CardHeader>
      <CardContent>
        {codeSent ? (
          <OtpCodeForm
            email={user.email}
            mobileNumber={user.mobileNumber}
            submitLabel="Verify account"
            onVerify={handleVerify}
            onResend={sendCode}
          />
        ) : (
          <div className="space-y-4">
            <div className="rounded-lg bg-blue-50 dark:bg-blue-950/40 p-4 text-sm text-blue-900 dark:text-blue-100 space-y-1">
              <p className="break-all"><span className="font-medium">Email:</span> {user.email}</p>
              <p><span className="font-medium">Mobile:</span> {user.mobileNumber || "-"}</p>
            </div>
            {sendError && <p className="text-sm text-destructive">{sendError}</p>}
            <Button className="w-full" onClick={handleFirstSend} disabled={sending}>
              {sending ? "Sending..." : "Send verification code"}
            </Button>
          </div>
        )}
      </CardContent>
      <CardFooter className="justify-center">
        <button
          type="button"
          onClick={() => navigate(home, { replace: true })}
          className="text-sm text-gray-600 dark:text-gray-300 hover:underline"
        >
          Skip for now
        </button>
      </CardFooter>
    </Card>
  )
}
