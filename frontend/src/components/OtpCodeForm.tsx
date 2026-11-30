import React, { useEffect, useState } from "react"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Button } from "@/components/ui/button"
import { Mail, Phone } from "lucide-react"
import { OTP_RESEND_COOLDOWN, apiErrorMessage } from "@/lib/otp"

interface OtpCodeFormProps {
  email?: string | null
  mobileNumber?: string | null
  submitLabel?: string
  /** Seconds before "Resend" is enabled; pass 0 if no code has been sent yet. */
  initialCooldown?: number
  onVerify: (code: string) => Promise<void>
  onResend: () => Promise<void>
}

/** Destination summary, 6-digit code input and a resend button with cooldown. */
export function OtpCodeForm({
  email,
  mobileNumber,
  submitLabel = "Verify",
  initialCooldown = OTP_RESEND_COOLDOWN,
  onVerify,
  onResend,
}: OtpCodeFormProps) {
  const [code, setCode] = useState("")
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const [resending, setResending] = useState(false)
  const [cooldown, setCooldown] = useState(initialCooldown)

  useEffect(() => {
    if (cooldown <= 0) return
    const timer = setTimeout(() => setCooldown((c) => c - 1), 1000)
    return () => clearTimeout(timer)
  }, [cooldown])

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!/^\d{6}$/.test(code)) {
      setError("Enter the 6-digit code")
      return
    }
    setError(null)
    setSubmitting(true)
    try {
      await onVerify(code)
    } catch (err: any) {
      setError(apiErrorMessage(err, "Invalid or expired code"))
    } finally {
      setSubmitting(false)
    }
  }

  const handleResend = async () => {
    setError(null)
    setResending(true)
    try {
      await onResend()
      setCode("")
      setCooldown(OTP_RESEND_COOLDOWN)
    } catch (err: any) {
      setError(apiErrorMessage(err, "Could not resend the code. Please try again."))
    } finally {
      setResending(false)
    }
  }

  return (
    <div className="space-y-4">
      {(email || mobileNumber) && (
        <div className="rounded-lg bg-blue-50 dark:bg-blue-950/40 p-4 space-y-2">
          {email && (
            <div className="flex items-center gap-3">
              <Mail className="w-4 h-4 text-blue-600 dark:text-blue-300 shrink-0" />
              <span className="text-sm font-medium text-blue-900 dark:text-blue-100 break-all">{email}</span>
            </div>
          )}
          {mobileNumber && (
            <div className="flex items-center gap-3">
              <Phone className="w-4 h-4 text-blue-600 dark:text-blue-300 shrink-0" />
              <span className="text-sm font-medium text-blue-900 dark:text-blue-100">{mobileNumber}</span>
            </div>
          )}
        </div>
      )}

      <form onSubmit={handleSubmit} className="space-y-4">
        <div className="space-y-2">
          <Label htmlFor="otpCode">Verification code</Label>
          <Input
            id="otpCode"
            inputMode="numeric"
            autoComplete="one-time-code"
            maxLength={6}
            placeholder="••••••"
            value={code}
            onChange={(e) => setCode(e.target.value.replace(/\D/g, "").slice(0, 6))}
            className="text-center text-xl font-mono tracking-[0.5em]"
            aria-invalid={!!error}
            autoFocus
          />
          {error && <p className="text-sm text-destructive">{error}</p>}
        </div>
        <Button type="submit" className="w-full" disabled={submitting}>
          {submitting ? "Verifying..." : submitLabel}
        </Button>
      </form>

      <div className="text-center text-sm text-gray-600 dark:text-gray-300">
        Didn't get a code?{" "}
        <button
          type="button"
          onClick={handleResend}
          disabled={cooldown > 0 || resending}
          className="font-medium text-primary hover:underline disabled:text-gray-400 disabled:no-underline disabled:cursor-not-allowed"
        >
          {resending ? "Sending..." : cooldown > 0 ? `Resend in ${cooldown}s` : "Resend code"}
        </button>
      </div>
    </div>
  )
}
