import { Link } from "react-router-dom"
import { ShieldAlert } from "lucide-react"
import { useAuth } from "@/context/AuthContext"

/** Shown inside the app layouts until the signed-in user verifies their email and phone. */
export function VerificationBanner() {
  const { user, isVerified } = useAuth()
  if (!user || isVerified) return null

  return (
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1 border-b border-amber-200 bg-amber-50 px-6 py-2 text-sm text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-100">
      <ShieldAlert className="h-4 w-4 shrink-0" />
      <span>Your email and mobile number aren't verified yet.</span>
      <Link to="/verify-account" className="font-medium underline underline-offset-2 hover:no-underline">
        Verify now
      </Link>
    </div>
  )
}
