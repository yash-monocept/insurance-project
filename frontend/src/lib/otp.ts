/** Matches OtpService.RESEND_COOLDOWN_SECONDS on the backend. */
export const OTP_RESEND_COOLDOWN = 30

export function apiErrorMessage(err: any, fallback: string): string {
  return err?.response?.data?.message || fallback
}
