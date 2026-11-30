"use client"

import React from "react"
import { Navigate, useNavigate } from "react-router-dom"
import { ShieldCheck } from "lucide-react"
import { useAuth } from "@/context/AuthContext"
import { useToast } from "@/components/ui/use-toast"
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card"
import { OtpCodeForm } from "@/components/OtpCodeForm"

/** Step 2 of sign-up. The account is only created once this code is verified. */
export default function OtpVerification() {
  const { pendingRegistration, verifyRegistration, resendRegistrationOtp, cancelRegistration } = useAuth()
  const { toast } = useToast()
  const navigate = useNavigate()

  if (!pendingRegistration) return <Navigate to="/register" replace />

  const handleVerify = async (code: string) => {
    await verifyRegistration(code)
    toast({ title: "Account created", description: "Your email and phone are verified. Welcome!" })
    navigate("/customer/dashboard", { replace: true })
  }

  const handleResend = async () => {
    await resendRegistrationOtp()
    toast({ title: "Code resent", description: "Check your email and phone for the new code." })
  }

  const startOver = () => {
    cancelRegistration()
    navigate("/register", { replace: true })
  }

  return (
    <Card className="w-full max-w-md mx-auto mt-10 shadow-xl">
      <CardHeader className="text-center">
        <div className="flex justify-center mb-2">
          <div className="w-12 h-12 rounded-full bg-blue-50 dark:bg-blue-950/40 flex items-center justify-center text-blue-600 dark:text-blue-300">
            <ShieldCheck size={24} />
          </div>
        </div>
        <CardTitle className="text-2xl">Verify your details</CardTitle>
        <CardDescription>Enter the 6-digit code we sent to finish creating your account.</CardDescription>
      </CardHeader>
      <CardContent>
        <OtpCodeForm
          email={pendingRegistration.email}
          mobileNumber={pendingRegistration.mobileNumber}
          submitLabel="Verify & create account"
          onVerify={handleVerify}
          onResend={handleResend}
        />
      </CardContent>
      <CardFooter className="justify-center">
        <button type="button" onClick={startOver} className="text-sm text-gray-600 dark:text-gray-300 hover:underline">
          Wrong email or number? Start over
        </button>
      </CardFooter>
    </Card>
  )
}
